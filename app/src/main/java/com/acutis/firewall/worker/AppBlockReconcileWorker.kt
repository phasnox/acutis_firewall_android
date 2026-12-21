package com.acutis.firewall.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.acutis.firewall.service.AppBlockManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

@HiltWorker
class AppBlockReconcileWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val appBlockManager: AppBlockManager
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            appBlockManager.reconcileAndSchedule()
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "App block reconcile failed", e)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "AppBlockReconcileWorker"
        private const val WORK_NAME = "app_block_reconcile"
        private const val INTERVAL_MINUTES = 15L

        fun setEnabled(context: Context, enabled: Boolean) {
            val workManager = WorkManager.getInstance(context)
            if (enabled) {
                val request = PeriodicWorkRequestBuilder<AppBlockReconcileWorker>(
                    INTERVAL_MINUTES,
                    TimeUnit.MINUTES
                ).build()
                workManager.enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            } else {
                workManager.cancelUniqueWork(WORK_NAME)
            }
        }
    }
}
