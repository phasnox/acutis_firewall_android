package com.acutis.firewall.service

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AppBlockReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AppBlockReceiverEntryPoint {
        fun appBlockManager(): AppBlockManager
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (!isHandledAction(action)) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    appContext,
                    AppBlockReceiverEntryPoint::class.java
                )
                entryPoint.appBlockManager().reconcileAndSchedule()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to reconcile app blocking after $action", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AppBlockReceiver"
        const val ACTION_RECONCILE = "com.acutis.firewall.action.APP_BLOCK_RECONCILE"

        private val HANDLED_ACTIONS = setOf(
            ACTION_RECONCILE,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED
        )

        private fun isHandledAction(action: String): Boolean {
            if (action in HANDLED_ACTIONS) return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                return action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
            }
            return false
        }
    }
}
