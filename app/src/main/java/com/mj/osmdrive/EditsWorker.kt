package com.mj.osmdrive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Refreshes "Map updates" every 6 hours, only on Wi-Fi (unmetered network). */
class EditsWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result =
        if (MapUpdates.refresh(applicationContext) == null) Result.success() else Result.retry()

    companion object {
        /** Right after a new map: get the changes made since it (on Wi-Fi). */
        fun once(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("my-edits-now", androidx.work.ExistingWorkPolicy.REPLACE,
                androidx.work.OneTimeWorkRequestBuilder<EditsWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()).build())
        }

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<EditsWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("my-edits", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
