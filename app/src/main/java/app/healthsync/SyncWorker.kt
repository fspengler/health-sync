package app.healthsync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.IOException
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        Syncer.run(applicationContext)
        runCatching { WidgetRenderer.refresh(applicationContext) }
        Result.success()
    } catch (e: IOException) {
        Prefs(applicationContext).lastStatus = "Background sync failed: ${e.message}"
        Result.retry()
    } catch (e: SecurityException) {
        // Happens when background reads aren't allowed. Opening the app syncs instead.
        Prefs(applicationContext).lastStatus = "Background read not allowed; open the app to sync"
        Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("health-sync", ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
