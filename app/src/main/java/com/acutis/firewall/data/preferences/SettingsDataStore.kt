package com.acutis.firewall.data.preferences

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val dataStore = context.dataStore

    /**
     * The copy of [uninstallProtectionRemoved] that Clear storage cannot reach: the
     * enabled state of a never-launched manifest component. Android keeps that in its
     * own package records, which clearing app data leaves alone and uninstalling removes.
     */
    private val tamperRecord = ComponentName(context, TAMPER_RECORD_CLASS)

    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val encryptedPrefs = EncryptedSharedPreferences.create(
        context,
        "secure_settings",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    companion object {
        private val FIREWALL_ENABLED = booleanPreferencesKey("firewall_enabled")
        private val PIN_ENABLED = booleanPreferencesKey("pin_enabled")
        private val ADULT_BLOCK_ENABLED = booleanPreferencesKey("adult_block_enabled")
        private val MALWARE_BLOCK_ENABLED = booleanPreferencesKey("malware_block_enabled")
        private val GAMBLING_BLOCK_ENABLED = booleanPreferencesKey("gambling_block_enabled")
        private val SOCIAL_MEDIA_BLOCK_ENABLED = booleanPreferencesKey("social_media_block_enabled")
        private val AUTO_START_ENABLED = booleanPreferencesKey("auto_start_enabled")
        private val LOCKDOWN_MODE_DETECTED = booleanPreferencesKey("lockdown_mode_detected")
        private val VPN_CONFLICT_DETECTED = booleanPreferencesKey("vpn_conflict_detected")
        private val DEFAULT_TIME_RULES_CREATED = booleanPreferencesKey("default_time_rules_created")
        private val INITIAL_DOWNLOAD_PROMPT_SHOWN = booleanPreferencesKey("initial_download_prompt_shown")
        private val UNINSTALL_PROTECTION_ENABLED = booleanPreferencesKey("uninstall_protection_enabled")
        private val UNINSTALL_PROTECTION_REMOVED = booleanPreferencesKey("uninstall_protection_removed")
        private val UNINSTALL_PROTECTION_SELF_DISABLE = booleanPreferencesKey("uninstall_protection_self_disable")
        private val CUSTOM_DNS_SERVER = stringPreferencesKey("custom_dns_server")
        private val EXCLUDED_APPS = stringSetPreferencesKey("excluded_apps")
        private val APP_BLOCK_SUSPENDED_PACKAGES = stringSetPreferencesKey("app_block_suspended_packages")
        private const val PIN_HASH_KEY = "pin_hash"
        private const val TAMPER_RECORD_CLASS = "com.acutis.firewall.admin.TamperRecord"
        private const val TAG = "SettingsDataStore"
    }

    val firewallEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[FIREWALL_ENABLED] ?: false
    }

    val pinEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[PIN_ENABLED] ?: false
    }

    val adultBlockEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[ADULT_BLOCK_ENABLED] ?: true
    }

    val malwareBlockEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[MALWARE_BLOCK_ENABLED] ?: true
    }

    val gamblingBlockEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[GAMBLING_BLOCK_ENABLED] ?: false
    }

    val socialMediaBlockEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[SOCIAL_MEDIA_BLOCK_ENABLED] ?: false
    }

    val autoStartEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[AUTO_START_ENABLED] ?: true
    }

    /**
     * A null value means automatic: the active network's DNS server. A missing key
     * is therefore the default mode, so upgrades need no migration.
     */
    val customDnsServer: Flow<String?> = dataStore.data.map { prefs ->
        prefs[CUSTOM_DNS_SERVER]
    }

    /**
     * Packages a parent added to the tunnel's exclusion list. Empty by default:
     * [com.acutis.firewall.service.VpnAppExclusions.BUILT_IN] is applied on top of
     * this at every establish() and is deliberately not stored.
     */
    val excludedApps: Flow<Set<String>> = dataStore.data.map { prefs ->
        prefs[EXCLUDED_APPS] ?: emptySet()
    }

    val appBlockSuspendedPackages: Flow<Set<String>> = dataStore.data.map { prefs ->
        prefs[APP_BLOCK_SUSPENDED_PACKAGES] ?: emptySet()
    }

    val lockdownModeDetected: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[LOCKDOWN_MODE_DETECTED] ?: false
    }

    /**
     * True while another VPN holds the single VpnService slot, so Acutis is not
     * filtering. Persisted so the Home alert survives process recreation; the
     * service records the conflict when it is displaced and clears it after a
     * successful establish.
     */
    val vpnConflictDetected: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[VPN_CONFLICT_DETECTED] ?: false
    }

    val uninstallProtectionEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[UNINSTALL_PROTECTION_ENABLED] ?: false
    }

    /**
     * Set when the device admin was removed WITHOUT the PIN - i.e. tampering.
     *
     * Read from two places. Once the admin is gone nothing greys out Clear storage, which
     * would wipe the DataStore copy and with it the alert, so [tamperRecord] counts too.
     */
    val uninstallProtectionRemoved: Flow<Boolean> = dataStore.data.map { prefs ->
        (prefs[UNINSTALL_PROTECTION_REMOVED] ?: false) || isTamperRecorded()
    }

    suspend fun isFirewallEnabled(): Boolean = firewallEnabled.first()

    suspend fun setFirewallEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[FIREWALL_ENABLED] = enabled
        }
    }

    suspend fun setPinEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PIN_ENABLED] = enabled
        }
    }

    suspend fun setAdultBlockEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[ADULT_BLOCK_ENABLED] = enabled
        }
    }

    suspend fun setMalwareBlockEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[MALWARE_BLOCK_ENABLED] = enabled
        }
    }

    suspend fun setGamblingBlockEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[GAMBLING_BLOCK_ENABLED] = enabled
        }
    }

    suspend fun setSocialMediaBlockEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[SOCIAL_MEDIA_BLOCK_ENABLED] = enabled
        }
    }

    suspend fun setAutoStartEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[AUTO_START_ENABLED] = enabled
        }
    }

    suspend fun setCustomDnsServer(dnsServer: String?) {
        dataStore.edit { prefs ->
            if (dnsServer == null) {
                prefs.remove(CUSTOM_DNS_SERVER)
            } else {
                prefs[CUSTOM_DNS_SERVER] = dnsServer
            }
        }
    }

    suspend fun setExcludedApps(packages: Set<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        dataStore.edit { prefs ->
            prefs[EXCLUDED_APPS] = cleaned
        }
    }

    suspend fun setAppBlockSuspendedPackages(packages: Set<String>) {
        dataStore.edit { prefs ->
            prefs[APP_BLOCK_SUSPENDED_PACKAGES] = packages
        }
    }

    suspend fun setLockdownModeDetected(detected: Boolean) {
        dataStore.edit { prefs ->
            prefs[LOCKDOWN_MODE_DETECTED] = detected
        }
    }

    suspend fun setVpnConflictDetected(detected: Boolean) {
        dataStore.edit { prefs ->
            prefs[VPN_CONFLICT_DETECTED] = detected
        }
    }

    suspend fun areDefaultTimeRulesCreated(): Boolean {
        return dataStore.data.first()[DEFAULT_TIME_RULES_CREATED] ?: false
    }

    suspend fun setDefaultTimeRulesCreated(created: Boolean) {
        dataStore.edit { prefs ->
            prefs[DEFAULT_TIME_RULES_CREATED] = created
        }
    }

    suspend fun setUninstallProtectionEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[UNINSTALL_PROTECTION_ENABLED] = enabled
        }
    }

    suspend fun setUninstallProtectionRemoved(removed: Boolean) {
        // First, so the emission this edit triggers already reads the matching record.
        recordTamper(removed)
        dataStore.edit { prefs ->
            prefs[UNINSTALL_PROTECTION_REMOVED] = removed
        }
    }

    private fun isTamperRecorded(): Boolean = runCatching {
        context.packageManager.getComponentEnabledSetting(tamperRecord) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    private fun recordTamper(removed: Boolean) {
        val state = if (removed) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        // DONT_KILL_APP: this runs inside our own receiver. SYNCHRONOUS (13+): written to
        // disk before returning, so a reboot straight afterwards cannot lose it.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PackageManager.DONT_KILL_APP or PackageManager.SYNCHRONOUS
        } else {
            PackageManager.DONT_KILL_APP
        }
        runCatching { context.packageManager.setComponentEnabledSetting(tamperRecord, state, flags) }
            .onFailure { Log.w(TAG, "Could not record tamper state outside app data", it) }
    }

    /**
     * Marks a removal as parent-initiated so the admin receiver does not raise a
     * tamper alert for it. Must be written AND awaited before removeActiveAdmin() -
     * onDisabled can arrive the instant that call returns.
     */
    suspend fun isUninstallProtectionSelfDisable(): Boolean {
        return dataStore.data.first()[UNINSTALL_PROTECTION_SELF_DISABLE] ?: false
    }

    suspend fun setUninstallProtectionSelfDisable(value: Boolean) {
        dataStore.edit { prefs ->
            prefs[UNINSTALL_PROTECTION_SELF_DISABLE] = value
        }
    }

    suspend fun isInitialDownloadPromptShown(): Boolean {
        return dataStore.data.first()[INITIAL_DOWNLOAD_PROMPT_SHOWN] ?: false
    }

    suspend fun setInitialDownloadPromptShown(shown: Boolean) {
        dataStore.edit { prefs ->
            prefs[INITIAL_DOWNLOAD_PROMPT_SHOWN] = shown
        }
    }

    fun setPin(pin: String) {
        val hash = hashPin(pin)
        encryptedPrefs.edit().putString(PIN_HASH_KEY, hash).apply()
    }

    fun verifyPin(pin: String): Boolean {
        val storedHash = encryptedPrefs.getString(PIN_HASH_KEY, null) ?: return false
        return hashPin(pin) == storedHash
    }

    fun hasPin(): Boolean {
        return encryptedPrefs.getString(PIN_HASH_KEY, null) != null
    }

    fun clearPin() {
        encryptedPrefs.edit().remove(PIN_HASH_KEY).apply()
    }

    private fun hashPin(pin: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(pin.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
