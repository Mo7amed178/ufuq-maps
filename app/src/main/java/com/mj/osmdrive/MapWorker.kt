package com.mj.osmdrive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.mj.osmdrive.MapDownload.autoMap
import java.util.concurrent.TimeUnit

/** Gets a newer map every 3 days, only on Wi-Fi. It's put in use the next time the app starts. */
class MapWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val c = applicationContext
        // The first download is the user's own choice (Welcome page).
        if (!c.autoMap || MapDownload.mapFile(c) == null) return Result.success()
        return if (MapDownload.run(c, hand = false, allowMobileData = false) { isStopped }) Result.success() else Result.retry()
    }

    companion object {
        const val DAYS = 3L
        fun schedule(context: Context) {
            val work = WorkManager.getInstance(context)
            if (!context.autoMap) { work.cancelUniqueWork(NAME); return }
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<MapWorker>(DAYS, TimeUnit.DAYS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                    .build())
        }
        private const val NAME = "map-file"
    }
}
