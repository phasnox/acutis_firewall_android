package com.acutis.firewall.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.acutis.firewall.MainActivity
import com.acutis.firewall.R
import com.acutis.firewall.data.db.BlockedSiteDao
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.data.repository.TimeRuleRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@AndroidEntryPoint
class FirewallVpnService : VpnService() {

    @Inject
    lateinit var blockedSiteDao: BlockedSiteDao

    @Inject
    lateinit var settingsDataStore: SettingsDataStore

    @Inject
    lateinit var timeRuleRepository: TimeRuleRepository

    @Volatile
    private var isRunning = false
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var blockedDomains: Set<String> = emptySet()

    /**
     * TCP flows this tunnel is answering, keyed by the client/server 4-tuple. Only
     * needed to reassemble a query split across segments; DNS over TCP connections
     * are short-lived, so [MAX_TCP_FLOWS] bounds the map instead of tracking ages.
     */
    private val tcpFlows = ConcurrentHashMap<String, TcpFlow>()
    private val tcpMutex = Mutex()

    private class TcpFlow(val serverIsn: Long) {
        val stream = DnsStreamBuffer()
    }

    /**
     * Ordering for starts, the automatic retry, stops, onRevoke and the packet
     * loop. Only the gate's first teardown runs; it also refuses to let a start
     * that a stop already invalidated publish a tunnel or persist "enabled".
     */
    private val gate = VpnLifecycleGate<ParcelFileDescriptor>()

    companion object {
        private const val TAG = "FirewallVPN"
        const val ACTION_START = "com.acutis.firewall.START_VPN"
        const val ACTION_STOP = "com.acutis.firewall.STOP_VPN"
        const val ACTION_REFRESH_BLOCKLIST = "com.acutis.firewall.REFRESH_BLOCKLIST"
        const val ACTION_REFRESH_DNS = "com.acutis.firewall.REFRESH_DNS"
        const val ACTION_REFRESH_EXCLUSIONS = "com.acutis.firewall.REFRESH_EXCLUSIONS"

        /**
         * Set only by the in-app path that has already verified the PIN. Absent on
         * the notification action, which is why the notification can no longer stop
         * the firewall on its own.
         */
        const val EXTRA_PIN_VERIFIED = "com.acutis.firewall.EXTRA_PIN_VERIFIED"

        /**
         * Set by the boot/update receiver. Automatic starts may retry a failed
         * establish() once because they can race the system's VPN readiness, and
         * they yield the slot while another VPN is active instead of displacing
         * it. A user tap must not silently retry a revoked consent.
         */
        const val EXTRA_AUTOMATIC = "com.acutis.firewall.EXTRA_AUTOMATIC"
        private const val NOTIFICATION_ID = 1
        private const val LOCKDOWN_WARNING_NOTIFICATION_ID = 2
        private const val CHANNEL_ID = "firewall_channel"
        private const val WARNING_CHANNEL_ID = "firewall_warning_channel"
        private const val VPN_ADDRESS = "10.0.0.2"
        /** ULA address so the tunnel can carry IPv6 DNS. Nothing else is routed over it. */
        private const val VPN_ADDRESS_V6 = "fd00:ac15::2"
        private const val MTU = 1500
        private const val DNS_PORT = 53

        /** Per-candidate wait; a dead server must not consume the client's DNS budget. */
        private const val UPSTREAM_TIMEOUT_MS = 1500

        /** Wait before the single automatic-start establish() retry. */
        private const val BOOT_RETRY_DELAY_MS = 5000L

        /** Upper bound on remembered TCP flows; DNS over TCP connections are short-lived. */
        private const val MAX_TCP_FLOWS = 128

        // Fallback DNS if system DNS is not available
        private val FALLBACK_DNS = InetAddress.getByName("1.1.1.1")
    }

    // Upstream DNS servers, best first. The first entry is what the next query tries;
    // forwardToUpstream() promotes whichever address answers and skips the rest.
    @Volatile
    private var upstreamOrder: List<InetAddress> = listOf(FALLBACK_DNS)

    // Serializes selection so a stale startup snapshot cannot overwrite a refresh.
    private val dnsMutex = Mutex()

    /**
     * The boot restore can establish the tunnel before the underlying network has
     * installed its routes: every upstream send then fails with ENETUNREACH and,
     * because nothing re-reads the resolvers, DNS stays dead until the user toggles
     * the firewall. Watching the default network and re-running selection when it
     * becomes available closes that window.
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            if (isRunning) {
                Log.d(TAG, "Default network available, refreshing upstream DNS")
                refreshDns()
            }
        }

        override fun onLinkPropertiesChanged(
            network: android.net.Network,
            linkProperties: android.net.LinkProperties,
        ) {
            if (isRunning) refreshDns()
        }
    }

    private fun registerNetworkCallback() {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
        }.onFailure { Log.w(TAG, "Could not register network callback", it) }
    }

    private fun unregisterNetworkCallback() {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
    }

    private fun getSystemDnsServers(): List<InetAddress> {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = connectivityManager.activeNetwork ?: return emptyList()
        val linkProperties = connectivityManager.getLinkProperties(activeNetwork) ?: return emptyList()
        return linkProperties.dnsServers
    }

    /**
     * The user's upstream override, or null for automatic. An unparseable persisted
     * value is logged and treated as automatic instead of blocking VPN startup.
     */
    private suspend fun getConfiguredDnsServer(): InetAddress? {
        val configured = settingsDataStore.customDnsServer.first() ?: return null
        val address = parseDnsServerAddress(configured)
        if (address == null) {
            Log.w(TAG, "Ignoring invalid custom DNS server: $configured")
        }
        return address
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        createWarningNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val automatic = intent?.getBooleanExtra(EXTRA_AUTOMATIC, false) ?: false
                if (enterForeground()) {
                    // Claimed here, on the command thread, before the coroutine
                    // exists: a stop delivered after this point is that
                    // lifecycle's stop and invalidates the attempt, while a fresh
                    // start after a completed stop gets a new attempt.
                    val attempt = gate.begin()
                    if (attempt != null) {
                        startVpn(attempt, retryOnEstablishFailure = automatic, automatic = automatic)
                    } else {
                        Log.d(TAG, "Start ignored, a start is already in progress or running")
                    }
                } else stopSelf()
            }
            ACTION_STOP -> handleStopRequest(
                intent?.getBooleanExtra(EXTRA_PIN_VERIFIED, false) ?: false
            )
            ACTION_REFRESH_BLOCKLIST -> refreshBlocklist()
            ACTION_REFRESH_DNS -> refreshDns()
            ACTION_REFRESH_EXCLUSIONS -> rebuildTunnel()
            null -> {
                // Service was restarted by the system, check if we should be running.
                if (!enterForeground()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                // Claim synchronously too: a stop delivered while the persisted
                // flag is read must invalidate this restart, not race it.
                val attempt = gate.begin()
                if (attempt == null) {
                    Log.d(TAG, "Service restart ignored, a start is already in progress")
                    return START_STICKY
                }
                serviceScope.launch {
                    try {
                        if (settingsDataStore.isFirewallEnabled()) {
                            Log.d(TAG, "Service restarted by system, restarting VPN")
                            startVpn(attempt, retryOnEstablishFailure = true, automatic = true)
                        } else {
                            abandonStart(attempt) { stopSelf() }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error checking whether to restore the firewall", e)
                        abandonStart(attempt) {
                            settingsDataStore.setFirewallEnabled(false)
                            stopSelf()
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    /**
     * Posts the ongoing notification before any database or tunnel work: a cold
     * start after an app update can outlast the five-second window and the process
     * is killed with ForegroundServiceDidNotStartInTimeException.
     *
     * Returns false when Android refuses foreground promotion
     * (ForegroundServiceStartNotAllowedException — seen in production on Android 16
     * when a START_STICKY redelivery arrives while the app is backgrounded). The
     * caller must stop instead of letting the exception kill the process; the boot
     * receiver or the next user toggle brings protection back.
     */
    private fun enterForeground(): Boolean {
        return try {
            startForeground(NOTIFICATION_ID, createNotification())
            true
        } catch (e: Exception) {
            Log.w(TAG, "Foreground promotion refused, stopping service", e)
            false
        }
    }

    /**
     * The notification's "Disable Firewall" action used to stop the VPN outright,
     * which let a child kill every protection with one tap and no PIN. Gating here
     * rather than in the notification's PendingIntent closes the hole for any caller.
     */
    private fun handleStopRequest(pinVerified: Boolean) {
        if (pinVerified) {
            stopVpn()
            return
        }
        serviceScope.launch {
            val pinEnabled = settingsDataStore.pinEnabled.first() && settingsDataStore.hasPin()
            if (!pinEnabled) {
                stopVpn()
            } else {
                Log.d(TAG, "Stop requested without PIN verification - prompting instead")
                val intent = Intent(this@FirewallVpnService, MainActivity::class.java).apply {
                    action = Intent.ACTION_MAIN
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(MainActivity.EXTRA_REQUEST_DISABLE, true)
                }
                runCatching { startActivity(intent) }
                    .onFailure { Log.w(TAG, "Could not open app for PIN entry", it) }
            }
        }
    }

    /**
     * Builds the tunnel and runs it. [attempt] was claimed synchronously by
     * onStartCommand through [VpnLifecycleGate.begin], so a stop delivered from
     * that point on invalidates this attempt; [automatic] marks starts the user did
     * not ask for: boot, update restore, START_STICKY redelivery and the one retry
     * those allow. Those yield the VPN slot to another running VPN instead of
     * trading it back and forth; [retryOnEstablishFailure] additionally permits the
     * single delayed retry of an establish() that raced the platform's VPN
     * readiness.
     */
    private fun startVpn(
        attempt: VpnStartAttempt,
        retryOnEstablishFailure: Boolean,
        automatic: Boolean,
    ) {
        serviceScope.launch {
            // On a successful commit the gate owns the descriptor; otherwise this
            // coroutine still does and closes it, including when a stop won while
            // establish() was blocked.
            var pendingTunnel: ParcelFileDescriptor? = null
            try {
                var remainingAttempts = if (retryOnEstablishFailure) 2 else 1
                while (true) {
                    // Checked before every expensive step and again after the retry
                    // delay: a stop that landed before this coroutine ran, during
                    // setup or during the delay wins over the whole start.
                    if (!gate.isCurrent(attempt)) {
                        Log.d(TAG, "Start was stopped, abandoning it")
                        return@launch
                    }

                    if (VpnConflictDetector.shouldDeferToActiveVpn(
                            automatic = automatic,
                            vpnActive = VpnConflictDetector.isVpnActive(this@FirewallVpnService),
                        )
                    ) {
                        // prepare()/establish() are never reached: two VPNs would
                        // trade the single slot back and forth. Record why
                        // protection is off instead of disappearing silently.
                        Log.w(TAG, "Another VPN is active, not taking the slot")
                        stopWithConflict(attempt)
                        return@launch
                    }

                    // Get system DNS before starting VPN (VPN will change network properties)
                    val systemDnsServers = getSystemDnsServers()

                    dnsMutex.withLock {
                        upstreamOrder = UpstreamDns.candidates(
                            systemServers = systemDnsServers,
                            override = getConfiguredDnsServer(),
                            fallback = FALLBACK_DNS,
                        )
                        Log.d(TAG, "Upstream DNS candidates: $upstreamOrder")
                    }

                    blockedDomains = loadBlockedDomains()
                    Log.d(TAG, "Loaded ${blockedDomains.size} blocked domains")
                    // Log first 10 domains for debugging
                    blockedDomains.take(10).forEach { Log.d(TAG, "  Blocked: $it") }

                    val builder = Builder()
                        .setSession("Acutis Firewall")
                        .setMtu(MTU)
                        .addAddress(VPN_ADDRESS, 24)
                        .addAddress(VPN_ADDRESS_V6, 64)
                        // What the framework resolver hands to apps that ask for one.
                        // Both are routed below, so those queries arrive here.
                        .addDnsServer(InterceptDns.IPV4.first())
                        .addDnsServer(InterceptDns.IPV6.first())
                        // establish() returns a non-blocking tunnel by default. The
                        // packet loop below relies on a blocking read; without this,
                        // read() returns immediately when the queue is empty (0 or
                        // EAGAIN) and the loop either exits or spins.
                        .setBlocking(true)

                    // Only resolver addresses are routed. Everything else keeps
                    // leaving directly, and this tunnel has no forwarder for it, so a
                    // broader route would black-hole that traffic.
                    InterceptDns.IPV4.forEach { builder.addRoute(it, 32) }
                    InterceptDns.IPV6.forEach { builder.addRoute(it, 128) }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        builder.setMetered(false)
                    }

                    // Apps that refuse to run behind any tunnel are denied access to
                    // this one. Only establish() applies the list, which is why a
                    // change in Settings rebuilds the tunnel. An excluded app's DNS is
                    // no longer filtered; see VpnAppExclusions.
                    val exclusions = VpnAppExclusions.BUILT_IN.map { it.packageName } +
                        settingsDataStore.excludedApps.first()
                    exclusions.distinct().forEach { name ->
                        // The API documents NameNotFoundException for a package that
                        // is not installed; Android 16 took a missing package without
                        // throwing. Either way a throw here must not fail the whole
                        // start, so it is contained.
                        runCatching { builder.addDisallowedApplication(name) }
                            .onSuccess { Log.d(TAG, "Excluded from tunnel: $name") }
                            .onFailure { Log.d(TAG, "Not excluding $name: ${it.message}") }
                    }

                    // The setup above suspends (database, DataStore), so a stop can
                    // have won while it ran; establishing now would resurrect a
                    // tunnel the service no longer owns.
                    if (!gate.isCurrent(attempt)) {
                        Log.d(TAG, "Stopped while starting, abandoning start")
                        return@launch
                    }

                    // establish() returns null when consent is missing or revoked —
                    // including the boot-time window where the platform has not yet
                    // restored the app's VPN authorization. prepare() == null means
                    // consent is in place; a non-null intent means the user must
                    // re-consent, which no background retry can fix.
                    val consentIntent = prepare(this@FirewallVpnService)
                    if (consentIntent != null) {
                        Log.w(TAG, "VPN consent required, cannot start automatically")
                        abandonStart(attempt) {
                            settingsDataStore.setFirewallEnabled(false)
                            stopSelf()
                        }
                        return@launch
                    }

                    val established = builder.establish()
                    pendingTunnel = established

                    if (established != null) {
                        val tunnel = established
                        // commit() publishes enabled=true, registers callbacks and
                        // accepts the descriptor only while this attempt is still
                        // current; a stop that won first makes it return false.
                        val committed = gate.commit(attempt, tunnel) {
                            publishRunningTunnel()
                        }
                        if (!committed) {
                            // The stop already persisted "disabled"; it never saw
                            // this descriptor, so the start still closes it.
                            Log.d(TAG, "Stopped while establishing, discarding the tunnel")
                            return@launch
                        }
                        pendingTunnel = null
                        runVpnLoop(attempt, tunnel)
                        return@launch
                    }

                    Log.e(TAG, "Failed to establish VPN")
                    remainingAttempts--
                    if (remainingAttempts <= 0) {
                        // The persisted flag must follow reality: leaving it true
                        // shows "Firewall is enabled" while nothing is filtered.
                        abandonStart(attempt) {
                            settingsDataStore.setFirewallEnabled(false)
                            stopSelf()
                        }
                        return@launch
                    }
                    // An automatic start (boot, update restore) can race the
                    // system's VPN readiness and get null from establish(). One
                    // delayed retry recovers it; user-initiated starts do not retry
                    // because a consent problem will not heal. The retry keeps this
                    // same attempt, so a stop during the delay cancels it instead
                    // of being reset, and the loop top re-checks the active VPN
                    // before prepare()/establish().
                    delay(BOOT_RETRY_DELAY_MS)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error starting VPN", e)
                abandonStart(attempt) {
                    settingsDataStore.setFirewallEnabled(false)
                    stopSelf()
                }
            } finally {
                runCatching { pendingTunnel?.close() }
            }
        }
    }

    /**
     * Ends a start that never published (consent missing, establish() returned
     * null or setup threw), but only while [attempt] still owns the lifecycle: a
     * start that lost to a stop must not write "disabled" over the winner's
     * conflict record or stop a newer lifecycle.
     */
    private fun abandonStart(attempt: VpnStartAttempt, record: suspend () -> Unit) {
        gate.abandon(attempt) {
            runCatching { runBlocking { record() } }
                .onFailure { Log.w(TAG, "Could not record the failed start", it) }
        }
    }

    /**
     * Makes an established tunnel visible. Runs from [VpnLifecycleGate.commit]
     * under the gate's lock, so a stop either runs before the commit (and commit
     * refuses) or after it (and reverses everything published here). The persisted
     * writes go first: if either fails, commit does not happen and [startVpn]'s
     * catch records "disabled" instead of a half-published tunnel.
     */
    private fun publishRunningTunnel() {
        runBlocking {
            // The persisted flag must describe the tunnel that is actually up.
            settingsDataStore.setFirewallEnabled(true)
            // A tunnel is up, so any earlier conflict is stale: the other VPN
            // left (or this was a manual start) and filtering is real again.
            settingsDataStore.setVpnConflictDetected(false)
        }
        VpnConflictNotifier.clear(this)
        // The notification was already posted in onStartCommand() so the
        // foreground-service deadline is met before this slower setup.
        isRunning = true
        // Half-open flows from an earlier tunnel must not be answered on this one:
        // their sequence numbers belong to a client that is no longer listening.
        tcpFlows.clear()
        Log.d(TAG, "VPN established successfully")
        registerNetworkCallback()

        // Check if lockdown mode is enabled and warn user. Best-effort: the tunnel
        // is up and persisted by now, so a platform getter failing here must not
        // turn a successful start into a "failed" one.
        runCatching { checkLockdownMode() }
            .onFailure { Log.w(TAG, "Could not check lockdown mode", it) }
    }

    private suspend fun loadBlockedDomains(): Set<String> {
        return blockedSiteDao.getEnabledDomains()
            .map { it.lowercase().trimEnd('.') }
            .toSet()
    }

    /**
     * Reads the tunnel this attempt established. Both the descriptor and the
     * lifecycle token are passed in, so a loop whose lifecycle already ended can
     * never read — or tear down — the fresh tunnel a later start owns.
     */
    private fun runVpnLoop(attempt: VpnStartAttempt, tunnel: ParcelFileDescriptor) {
        serviceScope.launch {
            // A stop can win between commit() and this coroutine starting; the
            // teardown then owns the descriptor and could already have closed it.
            if (!gate.isRunning(attempt)) return@launch

            val inputStream = runCatching { FileInputStream(tunnel.fileDescriptor) }
                .getOrElse {
                    Log.d(TAG, "Tunnel closed before the packet loop started", it)
                    return@launch
                }
            val outputStream = runCatching { FileOutputStream(tunnel.fileDescriptor) }
                .getOrElse {
                    Log.d(TAG, "Tunnel closed before the packet loop started", it)
                    return@launch
                }
            val buffer = ByteArray(MTU)

            Log.d(TAG, "Starting VPN packet loop")

            while (gate.isRunning(attempt)) {
                try {
                    val length = inputStream.read(buffer)
                    if (length <= 0) {
                        // EOF or an empty read means the tunnel is gone; continuing
                        // would spin on an immediately-returning read.
                        Log.d(TAG, "Tunnel read returned $length, stopping VPN loop")
                        break
                    }
                    val packetData = buffer.copyOf(length)
                    handlePacket(packetData, outputStream)
                } catch (e: Exception) {
                    if (gate.isRunning(attempt)) {
                        Log.e(TAG, "Error in VPN loop", e)
                    }
                    break
                }
            }
            Log.d(TAG, "VPN loop ended")
            if (gate.isRunning(attempt)) {
                // The tunnel died without a user stop: the system revoked it, and
                // another VPN taking the slot is the usual reason. If a VPN is
                // active, report the conflict; tearDownIfRunning only lets this
                // loop tear down the tunnel it actually owned, and its single-winner
                // gate keeps onRevoke from duplicating the cleanup or warning.
                tearDownIfRunning(
                    attempt,
                    conflict = VpnConflictDetector.isVpnActive(this@FirewallVpnService),
                )
            }
        }
    }

    private fun handlePacket(packetData: ByteArray, outputStream: FileOutputStream) {
        // Anything that is not DNS to port 53 is traffic this tunnel cannot filter;
        // the routes keep everything else out of here in the first place.
        val inbound = DnsPacket.parse(packetData) ?: return
        if (inbound.isTcp) handleTcp(inbound, outputStream) else handleUdp(inbound, outputStream)
    }

    private fun handleUdp(inbound: DnsPacket.Inbound, outputStream: FileOutputStream) {
        serviceScope.launch(Dispatchers.IO) {
            val dnsResponse = processDnsQuery(inbound.payload, tcp = false) ?: return@launch
            writePacket(outputStream, DnsPacket.buildUdpResponse(inbound, dnsResponse))
        }
    }

    /**
     * Answers DNS over TCP, which needs a real peer: a handshake, the client's
     * length-prefixed query, then the framed answer and a close.
     *
     * Before this existed, TCP to a routed resolver entered the tunnel and was
     * dropped, so any query that fell back to TCP — a truncated UDP answer, mostly
     * — failed outright instead of being filtered.
     */
    private fun handleTcp(inbound: DnsPacket.Inbound, outputStream: FileOutputStream) {
        val key = flowKey(inbound)

        if (inbound.flags and DnsPacket.TCP_RST != 0) {
            tcpFlows.remove(key)
            return
        }

        if (inbound.payload.isEmpty()) {
            if (inbound.flags and DnsPacket.TCP_SYN == 0) return // bare ACK or FIN
            // Answered inline: the client cannot send its query until the SYN-ACK is
            // on the wire, and a coroutine hop would only delay that.
            val flow = newTcpFlow(key)
            writePacketNow(
                outputStream,
                tcpSegment(
                    inbound = inbound,
                    sequence = flow.serverIsn,
                    acknowledgement = inbound.sequence + 1,
                    flags = DnsPacket.TCP_SYN or DnsPacket.TCP_ACK,
                    mss = DnsPacket.maxTcpPayload(inbound.isIpv6, MTU),
                ),
            )
            return
        }

        serviceScope.launch(Dispatchers.IO) {
            tcpMutex.withLock {
                // A flow whose SYN was never seen — a tunnel restart, say — is still
                // answered; refusing would stall the client until its own timeout.
                val flow = tcpFlows[key] ?: newTcpFlow(key)
                val queries = flow.stream.append(inbound.payload)
                if (queries.isEmpty()) {
                    // Incomplete message: acknowledge the bytes so the client sends
                    // the rest instead of retransmitting them.
                    writePacket(
                        outputStream,
                        tcpSegment(
                            inbound = inbound,
                            sequence = flow.serverIsn + 1,
                            acknowledgement = nextExpected(inbound),
                            flags = DnsPacket.TCP_ACK,
                        ),
                    )
                    return@withLock
                }

                // Answers share one sequence space, so a pipelined second query is
                // answered on the connection it arrived on.
                var sequence = flow.serverIsn + 1
                queries.forEachIndexed { index, query ->
                    sequence = sendTcpAnswer(
                        inbound = inbound,
                        sequence = sequence,
                        response = processDnsQuery(query, tcp = true),
                        close = index == queries.lastIndex,
                        outputStream = outputStream,
                    )
                }
            }
        }
    }

    /**
     * Writes one framed answer and, when [close] is set, ends the connection.
     * Returns the sequence number a following answer must continue from.
     */
    private suspend fun sendTcpAnswer(
        inbound: DnsPacket.Inbound,
        sequence: Long,
        response: ByteArray?,
        close: Boolean,
        outputStream: FileOutputStream,
    ): Long {
        val acknowledgement = nextExpected(inbound)
        if (response == null) {
            // Nothing answered: close rather than leave the client waiting for a
            // reply that will never come.
            if (close) {
                writePacket(
                    outputStream,
                    tcpSegment(
                        inbound = inbound,
                        sequence = sequence,
                        acknowledgement = acknowledgement,
                        flags = DnsPacket.TCP_FIN or DnsPacket.TCP_ACK,
                    ),
                )
            }
            return sequence
        }

        val framed = DnsPacket.frameDns(response)
        val maxPayload = DnsPacket.maxTcpPayload(inbound.isIpv6, MTU)
        if (inbound.window in 1 until framed.size) {
            // Sent anyway: netd's window is far larger than any DNS message, and
            // holding bytes back would need a retransmission queue this tunnel does
            // not have.
            Log.w(
                TAG,
                "TCP answer of ${framed.size} bytes exceeds the client's ${inbound.window}-byte window",
            )
        }

        var next = sequence
        var offset = 0
        while (offset < framed.size) {
            val end = minOf(offset + maxPayload, framed.size)
            val lastSegment = end == framed.size
            val flags = DnsPacket.TCP_ACK or when {
                !lastSegment -> 0
                close -> DnsPacket.TCP_PSH or DnsPacket.TCP_FIN
                else -> DnsPacket.TCP_PSH
            }
            writePacket(
                outputStream,
                tcpSegment(
                    inbound = inbound,
                    sequence = next,
                    acknowledgement = acknowledgement,
                    flags = flags,
                    payload = framed.copyOfRange(offset, end),
                ),
            )
            next += end - offset
            offset = end
        }
        return next
    }

    /** Sequence number the client expects next: its payload, plus one for a SYN. */
    private fun nextExpected(inbound: DnsPacket.Inbound): Long =
        inbound.sequence + inbound.payload.size +
            (if (inbound.flags and DnsPacket.TCP_SYN != 0) 1 else 0)

    private fun tcpSegment(
        inbound: DnsPacket.Inbound,
        sequence: Long,
        acknowledgement: Long,
        flags: Int,
        payload: ByteArray = ByteArray(0),
        mss: Int? = null,
    ): ByteArray = DnsPacket.buildTcpSegment(
        isIpv6 = inbound.isIpv6,
        sourceIp = inbound.destIp,
        destIp = inbound.sourceIp,
        sourcePort = inbound.destPort,
        destPort = inbound.sourcePort,
        sequence = sequence,
        acknowledgement = acknowledgement,
        flags = flags,
        payload = payload,
        mss = mss,
    )

    private fun newTcpFlow(key: String): TcpFlow {
        if (tcpFlows.size >= MAX_TCP_FLOWS) {
            // Flows are short-lived, so dropping all of them costs at most one
            // retransmitted query and keeps the map from growing for the tunnel's
            // whole lifetime.
            tcpFlows.clear()
        }
        // Derived from the 4-tuple, so a retransmitted SYN gets the same ISN and the
        // client's stack accepts the duplicate SYN-ACK.
        val flow = TcpFlow(key.hashCode().toLong() and 0x7FFFFFFF)
        tcpFlows[key] = flow
        return flow
    }

    private fun flowKey(inbound: DnsPacket.Inbound): String = buildString(48) {
        inbound.sourceIp.forEach { append("%02x".format(it)) }
        append(':').append(inbound.sourcePort).append('>')
        inbound.destIp.forEach { append("%02x".format(it)) }
        append(':').append(inbound.destPort)
    }

    private suspend fun processDnsQuery(dnsPayload: ByteArray, tcp: Boolean): ByteArray? {
        if (dnsPayload.size < 12) return null

        val domain = extractDomainName(dnsPayload)
        Log.d(TAG, "DNS query for: $domain")

        if (domain != null) {
            // First check static blocklist
            if (shouldBlockDomain(domain)) {
                Log.d(TAG, "BLOCKING (blocklist): $domain")
                return createBlockedResponse(dnsPayload)
            }

            // Then check time rules (this also updates usage tracking)
            if (timeRuleRepository.checkAndUpdateTimeRule(domain)) {
                Log.d(TAG, "BLOCKING (time rule): $domain")
                return createBlockedResponse(dnsPayload)
            }
        }

        // Forward to upstream DNS
        Log.d(TAG, "Forwarding: $domain")
        return forwardToUpstream(dnsPayload, tcp)
    }

    private fun extractDomainName(dnsPayload: ByteArray): String? {
        try {
            val parts = mutableListOf<String>()
            var pos = 12 // Skip DNS header

            while (pos < dnsPayload.size) {
                val len = dnsPayload[pos].toInt() and 0xFF
                if (len == 0) break

                if ((len and 0xC0) == 0xC0) {
                    // Compression pointer - follow it
                    if (pos + 1 >= dnsPayload.size) break
                    val offset = ((len and 0x3F) shl 8) or (dnsPayload[pos + 1].toInt() and 0xFF)
                    return extractDomainFromOffset(dnsPayload, offset, parts)
                }

                pos++
                if (pos + len > dnsPayload.size) break
                parts.add(String(dnsPayload, pos, len, Charsets.US_ASCII))
                pos += len
            }

            return if (parts.isNotEmpty()) parts.joinToString(".").lowercase() else null
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing domain", e)
            return null
        }
    }

    private fun extractDomainFromOffset(data: ByteArray, startOffset: Int, existingParts: MutableList<String>): String? {
        var pos = startOffset
        while (pos < data.size) {
            val len = data[pos].toInt() and 0xFF
            if (len == 0) break
            if ((len and 0xC0) == 0xC0) break // Another pointer, stop

            pos++
            if (pos + len > data.size) break
            existingParts.add(String(data, pos, len, Charsets.US_ASCII))
            pos += len
        }
        return if (existingParts.isNotEmpty()) existingParts.joinToString(".").lowercase() else null
    }

    private fun shouldBlockDomain(domain: String): Boolean {
        val normalized = domain.lowercase().trimEnd('.')

        // Direct match
        if (blockedDomains.contains(normalized)) {
            return true
        }

        // Check parent domains and wildcards
        val parts = normalized.split(".")
        for (i in parts.indices) {
            val parent = parts.subList(i, parts.size).joinToString(".")
            if (blockedDomains.contains(parent)) {
                return true
            }
            if (blockedDomains.contains("*.$parent")) {
                return true
            }
        }

        return false
    }

    private fun createBlockedResponse(query: ByteArray): ByteArray {
        // Create NXDOMAIN response
        val response = query.copyOf()

        // Set QR=1 (response), RD=1 (recursion desired)
        response[2] = (0x81).toByte()
        // Set RA=1 (recursion available), RCODE=3 (NXDOMAIN)
        response[3] = (0x83).toByte()

        // ANCOUNT = 0
        response[6] = 0
        response[7] = 0

        // NSCOUNT = 0
        response[8] = 0
        response[9] = 0

        // ARCOUNT = 0
        response[10] = 0
        response[11] = 0

        return response
    }

    private fun forwardToUpstream(query: ByteArray, tcp: Boolean): ByteArray? {
        // A device DNS list usually holds one working server and one that never
        // answers (unroutable IPv6, stale DHCP entry). Trying only the first one —
        // as this did before — meant every query timed out and nothing resolved.
        // Walk the candidates and remember the one that answered.
        val candidates = upstreamOrder
        for (candidate in candidates) {
            val response = (
                if (tcp) queryUpstreamTcp(query, candidate) else queryUpstream(query, candidate)
                ) ?: continue
            if (candidates.first() != candidate) {
                upstreamOrder = UpstreamDns.promote(candidates, candidate)
                Log.d(TAG, "Upstream DNS now: $upstreamOrder")
            }
            return response
        }
        Log.e(TAG, "No upstream DNS answered, tried $candidates")
        return null
    }

    /**
     * DNS over TCP upstream, where each message carries a two-byte length prefix in
     * both directions. Used for the client's own TCP queries so a truncated UDP
     * answer can be retried over TCP without the tunnel dropping it.
     */
    private fun queryUpstreamTcp(query: ByteArray, upstream: InetAddress): ByteArray? {
        var socket: Socket? = null
        return try {
            socket = Socket()
            protect(socket) // CRITICAL: Prevent routing loop
            socket.connect(InetSocketAddress(upstream, DNS_PORT), UPSTREAM_TIMEOUT_MS)
            socket.soTimeout = UPSTREAM_TIMEOUT_MS

            val output = socket.getOutputStream()
            output.write(DnsPacket.frameDns(query))
            output.flush()

            val input = socket.getInputStream()
            val prefix = readFully(input, 2) ?: return null
            val length = ((prefix[0].toInt() and 0xFF) shl 8) or (prefix[1].toInt() and 0xFF)
            // Anything shorter than a DNS header is not an answer.
            if (length < 12) return null
            readFully(input, length)
        } catch (e: Exception) {
            Log.w(TAG, "Upstream $upstream did not answer over TCP: ${e.message}")
            null
        } finally {
            runCatching { socket?.close() }
                .onFailure { Log.d(TAG, "Could not close the upstream TCP socket", it) }
        }
    }

    /** Reads exactly [count] bytes, or null when the peer closes first. */
    private fun readFully(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buffer, read, count - read)
            if (n < 0) return null
            read += n
        }
        return buffer
    }

    private fun queryUpstream(query: ByteArray, upstream: InetAddress): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            protect(socket) // CRITICAL: Prevent routing loop
            // Short enough that a dead candidate costs a fraction of a browser's
            // DNS timeout, so the next candidate still answers in time.
            socket.soTimeout = UPSTREAM_TIMEOUT_MS

            val packet = DatagramPacket(query, query.size, upstream, DNS_PORT)
            socket.send(packet)

            val responseBuffer = ByteArray(1024)
            val responsePacket = DatagramPacket(responseBuffer, responseBuffer.size)
            socket.receive(responsePacket)

            responseBuffer.copyOf(responsePacket.length)
        } catch (e: Exception) {
            Log.w(TAG, "Upstream $upstream did not answer: ${e.message}")
            null
        } finally {
            socket?.close()
        }
    }

    private suspend fun writePacket(outputStream: FileOutputStream, packet: ByteArray) {
        withContext(Dispatchers.IO) { writePacketNow(outputStream, packet) }
    }

    /**
     * Blocking write, for the read loop: a TCP handshake answered from a coroutine
     * would reach the wire after the client had already given up on it.
     */
    private fun writePacketNow(outputStream: FileOutputStream, packet: ByteArray) {
        try {
            outputStream.write(packet)
            outputStream.flush()
        } catch (e: Exception) {
            Log.e(TAG, "Error writing packet", e)
        }
    }

    private fun stopVpn() {
        tearDown(conflict = false)
    }

    /**
     * Ends the current tunnel and starts a fresh one, so a changed exclusion list
     * takes effect. Done in place rather than as a stop and start from outside:
     * [finishTeardown] calls stopSelf(), and the platform then destroys the service -
     * and the tunnel the following start just established - while it settles.
     *
     * The service stays in the foreground throughout, and no "disabled" state is
     * recorded: protection is off only for the moment between the two tunnels.
     */
    private fun rebuildTunnel() {
        if (!enterForeground()) {
            stopSelf()
            return
        }
        if (!gate.stop { tunnel -> finishRebuildTeardown(tunnel) }) {
            Log.d(TAG, "No tunnel to end before the rebuild")
        }
        val attempt = gate.begin()
        if (attempt == null) {
            Log.d(TAG, "Rebuild ignored, a start is already in progress")
            return
        }
        startVpn(attempt, retryOnEstablishFailure = false, automatic = false)
    }

    /**
     * The rebuild's teardown. Unlike [finishTeardown] it keeps the service alive and
     * the ongoing notification up, and records nothing: a rebuild is not a stop.
     * Runs under the gate's lock, so the packet loop of the tunnel it closes cannot
     * tear down the one that replaces it.
     */
    private fun finishRebuildTeardown(tunnel: ParcelFileDescriptor?) {
        Log.d(TAG, "Rebuilding tunnel")
        isRunning = false
        unregisterNetworkCallback()
        tcpFlows.clear()
        runCatching { tunnel?.close() }
            .onFailure { Log.w(TAG, "Could not close the tunnel being rebuilt", it) }
    }

    /**
     * The single teardown for every way the tunnel can end: a user stop, a revoked
     * tunnel and a packet loop that lost its interface.
     *
     * The gate makes the first caller the only caller. Its worst rival — a start
     * still inside establish() — either already published, in which case this
     * teardown runs after it and reverses it, or has not, in which case the stop
     * latches first and the start's commit is refused. The persisted state is
     * written synchronously (runBlocking, as before) because the process can be
     * killed the moment stopSelf() returns; the notification is best-effort on top
     * of it and its failure must not undo the record. A normal stop clears any
     * stale conflict, while a conflict stop keeps and reports it.
     */
    private fun tearDown(conflict: Boolean) {
        val won = gate.stop { tunnel -> finishTeardown(conflict, tunnel) }
        if (!won) Log.d(TAG, "Teardown already handled, ignoring")
    }

    /**
     * The packet loop's own exit. Tied to the loop's attempt, so a loop from a
     * lifecycle that already ended cannot tear down the fresh tunnel a later start
     * owns; when a stop already won, the loser does nothing.
     */
    private fun tearDownIfRunning(attempt: VpnStartAttempt, conflict: Boolean) {
        val won = gate.stopIfRunning(attempt) { tunnel -> finishTeardown(conflict, tunnel) }
        if (!won) Log.d(TAG, "Tunnel already torn down, ignoring packet-loop exit")
    }

    /** An automatic start stood down because another VPN owns the slot. */
    private fun stopWithConflict(attempt: VpnStartAttempt) {
        val won = gate.stopIfCurrent(attempt) { tunnel ->
            finishTeardown(conflict = true, tunnel = tunnel)
        }
        if (!won) Log.d(TAG, "Start already stopped, not reporting a conflict")
    }

    /**
     * Runs at most once per lifecycle, under the gate's lock, so it cannot
     * interleave with a publication or with a later fresh start.
     */
    private fun finishTeardown(conflict: Boolean, tunnel: ParcelFileDescriptor?) {
        Log.d(TAG, "Stopping VPN (conflict=$conflict)")
        isRunning = false
        unregisterNetworkCallback()
        tcpFlows.clear()
        // Use runBlocking to ensure DataStore writes complete before stopping
        // service. A failed write must not skip the warning or the tunnel cleanup:
        // onRevoke runs on the main thread and must not throw into the framework.
        runCatching {
            runBlocking {
                settingsDataStore.setFirewallEnabled(false)
                settingsDataStore.setLockdownModeDetected(false)
                settingsDataStore.setVpnConflictDetected(conflict)
            }
        }.onFailure { Log.e(TAG, "Could not persist the stopped state", it) }
        runCatching { tunnel?.close() }
        // Remove the ongoing status first so the warning is not raced off screen.
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (conflict) {
            VpnConflictNotifier.show(this)
        } else {
            VpnConflictNotifier.clear(this)
        }
        stopSelf()
    }

    /**
     * The platform revoked the tunnel: either another VPN took the slot or the user
     * turned the VPN off from system settings. Only the former is a conflict, but
     * both must leave the persisted flag disabled so the UI cannot claim protection
     * that is gone. Runs on the main thread, hence the synchronous write in
     * [finishTeardown]; the gate's single teardown keeps an in-flight stop from
     * being duplicated or overwriting the winner's conflict state.
     */
    override fun onRevoke() {
        val anotherVpnActive = VpnConflictDetector.isVpnActive(this)
        Log.w(TAG, "VPN revoked (another VPN active=$anotherVpnActive)")
        tearDown(conflict = anotherVpnActive)
        super.onRevoke()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        // Closing the gate waits for any publication already under the gate's
        // lock, then takes the tunnel it published. Everything that publication
        // makes visible is undone afterwards, so a start that was mid-flight
        // cannot leave a callback registered or the flag enabled on a dead service.
        val tunnel = gate.destroy()
        isRunning = false
        unregisterNetworkCallback()
        runCatching { tunnel?.close() }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.vpn_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.vpn_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun createWarningNotificationChannel() {
        Log.d(TAG, "Creating warning notification channel")
        val channel = NotificationChannel(
            WARNING_CHANNEL_ID,
            "Firewall Warnings",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Important warnings about firewall configuration"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun checkLockdownMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val lockdownEnabled = isLockdownEnabled
            val alwaysOn = isAlwaysOn
            Log.d(TAG, "VPN status - isAlwaysOn: $alwaysOn, isLockdownEnabled: $lockdownEnabled")
            // Persisted here, while the gate still holds this lifecycle open, so a
            // stop that follows records "false" after it; a coroutine launched from
            // here could otherwise write "true" over the stopped state.
            runCatching {
                runBlocking { settingsDataStore.setLockdownModeDetected(lockdownEnabled) }
            }.onFailure { Log.e(TAG, "Could not persist the lockdown state", it) }
            if (lockdownEnabled) {
                Log.w(TAG, "VPN lockdown mode is enabled - internet may not work properly")
                // Save to DataStore so UI can show a dialog
                showLockdownWarning()
            }
        } else {
            Log.d(TAG, "Lockdown check skipped - requires API 29+, current: ${Build.VERSION.SDK_INT}")
        }
    }

    private fun showLockdownWarning() {
        Log.d(TAG, "Showing lockdown warning notification")
        try {
            val intent = Intent(android.provider.Settings.ACTION_VPN_SETTINGS)
            val pendingIntent = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(this, WARNING_CHANNEL_ID)
                .setContentTitle("VPN Lockdown Mode Detected")
                .setContentText("\"Block connections without VPN\" is enabled. This may cause internet issues.")
                .setStyle(NotificationCompat.BigTextStyle()
                    .bigText("\"Block connections without VPN\" is enabled in your device settings. Acutis Firewall only filters DNS traffic, so other connections may be blocked. Tap to open VPN settings and disable this option."))
                .setSmallIcon(R.drawable.ic_shield)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()

            getSystemService(NotificationManager::class.java)
                .notify(LOCKDOWN_WARNING_NOTIFICATION_ID, notification)
            Log.d(TAG, "Lockdown warning notification sent")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show lockdown warning", e)
        }
    }

    private fun createNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FirewallVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_shield, getString(R.string.disable_firewall), stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    /**
     * Switches the upstream without touching interception. Deliberately not gated on
     * [isRunning]: a save racing VPN establishment must still update the field, and a
     * refresh while stopped is harmless because the next start rereads the preference.
     *
     * The automatic candidates are re-read here too, so a settings save on a network
     * whose resolvers changed does not keep forwarding to the old list.
     */
    private fun refreshDns() {
        serviceScope.launch {
            val systemDnsServers = getSystemDnsServers()
            dnsMutex.withLock {
                val override = getConfiguredDnsServer()
                val fresh = UpstreamDns.candidates(
                    systemServers = systemDnsServers,
                    override = override,
                    fallback = FALLBACK_DNS,
                )
                upstreamOrder = UpstreamDns.merge(
                    fresh = fresh,
                    current = upstreamOrder,
                    override = override,
                    fallback = FALLBACK_DNS,
                )
                Log.d(TAG, "Upstream DNS candidates: $upstreamOrder")
            }
        }
    }

    fun refreshBlocklist() {
        Log.d(TAG, "Refresh blocklist requested, isRunning=$isRunning")
        if (!isRunning) {
            Log.d(TAG, "VPN not running, skipping refresh")
            return
        }
        serviceScope.launch {
            try {
                val previousSize = blockedDomains.size
                blockedDomains = loadBlockedDomains()
                Log.d(TAG, "Refreshed blocklist: $previousSize -> ${blockedDomains.size} domains")
                // Log some newly added domains for debugging
                if (blockedDomains.size > previousSize) {
                    blockedDomains.take(5).forEach { Log.d(TAG, "  Sample domain: $it") }
                }
            } catch (e: Exception) {
                // Keep the previous set rather than crash or filter with an empty
                // list; the next refresh retries.
                Log.e(TAG, "Blocklist refresh failed, keeping ${blockedDomains.size} domains", e)
            }
        }
    }
}
