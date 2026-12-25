package app.xtrmeplayer.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.xtrmeplayer.R
import app.xtrmeplayer.data.CrashLog
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.data.SyncManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Signed out: the periodic job can still fire once more, and there is nothing to update.
        if (!CredentialStore(applicationContext).load().configured) return Result.success()
        return try {
            // Android 12+ can refuse a foreground service start; syncing quietly is still fine.
            try { setForeground(createForegroundInfo()) } catch (_: Exception) {}
            SyncManager(applicationContext).refresh(progress = { p -> setProgressAsync(workDataOf(KEY_STAGE to p.text, KEY_READY to p.catalogueReady)) })
            Result.success()
        } catch (e: CancellationException) {
            throw e // stopped or replaced by a newer update: not a failure to report
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            CrashLog.note(applicationContext, "Update failed (attempt ${runAttemptCount + 1})", e)
            PlayerDb.get(applicationContext).putMeta("sync_error", message)
            if (runAttemptCount < 3) Result.retry() else Result.failure(workDataOf(KEY_ERROR to message))
        }
    }

    private fun createForegroundInfo(): ForegroundInfo {
        createChannel(applicationContext)
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tv)
            .setContentTitle(applicationContext.getString(R.string.updating))
            .setContentText(applicationContext.getString(R.string.updating_detail))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val CHANNEL_ID = "catalogue_sync"
        private const val NOTIFICATION_ID = 41
        private const val PERIODIC = "periodic-sync"
        const val MANUAL = "manual-sync"
        const val KEY_STAGE = "stage"
        const val KEY_READY = "ready"
        const val KEY_ERROR = "error"

        fun createChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, context.getString(R.string.sync_channel), NotificationManager.IMPORTANCE_LOW,
            ).apply { description = context.getString(R.string.sync_description) })
        }

        fun schedule(context: Context) {
            createChannel(context)
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val periodic = PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS, 1, TimeUnit.HOURS)
                .setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic,
            )
        }

        /** [replace] restarts a sync that is already running (new login); false leaves a running one alone. */
        fun refreshNow(context: Context, replace: Boolean = true) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(MANUAL, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        }
    }
}
