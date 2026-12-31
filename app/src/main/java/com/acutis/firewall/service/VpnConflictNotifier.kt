package com.acutis.firewall.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.acutis.firewall.MainActivity
import com.acutis.firewall.R

/**
 * Warning that another VPN took Android's only VpnService slot.
 *
 * As with UninstallProtectionNotifier, the notification is only half the story:
 * POST_NOTIFICATIONS may drop it on Android 13+, so the reliable record is
 * SettingsDataStore.vpnConflictDetected, which the Home screen reads. Every call
 * here is best-effort and must never take the service down with it.
 */
internal object VpnConflictNotifier {

    private const val TAG = "VpnConflictNotifier"

    /** 1 is the ongoing status, 2 lockdown, 3 uninstall tampering. */
    private const val CONFLICT_NOTIFICATION_ID = 4

    // Must match FirewallVpnService.WARNING_CHANNEL_ID. Channel creation is
    // idempotent, but the first creator wins on name and importance, so these are
    // kept identical on purpose.
    private const val WARNING_CHANNEL_ID = "firewall_warning_channel"

    fun show(context: Context) {
        runCatching {
            ensureChannel(context)

            val message = context.getString(R.string.vpn_conflict_message)
            val notification = NotificationCompat.Builder(context, WARNING_CHANNEL_ID)
                .setContentTitle(context.getString(R.string.vpn_conflict_title))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setSmallIcon(R.drawable.ic_shield)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(contentIntent(context))
                .setAutoCancel(true)
                .build()

            context.getSystemService(NotificationManager::class.java)
                .notify(CONFLICT_NOTIFICATION_ID, notification)
            Log.d(TAG, "VPN conflict warning posted")
        }.onFailure { Log.e(TAG, "Failed to post VPN conflict warning", it) }
    }

    /** Removes a stale warning after a successful start or an intentional stop. */
    fun clear(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .cancel(CONFLICT_NOTIFICATION_ID)
        }.onFailure { Log.e(TAG, "Failed to clear VPN conflict warning", it) }
    }

    private fun contentIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        CONFLICT_NOTIFICATION_ID,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannel(
            WARNING_CHANNEL_ID,
            context.getString(R.string.warning_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.warning_channel_description)
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }
}