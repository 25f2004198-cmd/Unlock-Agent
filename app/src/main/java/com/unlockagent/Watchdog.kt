package com.unlockagent

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log

/**
 * Every ~15 minutes (Android's minimum), makes sure the always-on service is running.
 * Phones that aggressively kill background apps would otherwise silently stop the lock.
 */
class Watchdog : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        UnlockService.start(this)
        return false // nothing left running
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        private const val JOB_ID = 42

        fun schedule(context: Context) {
            try {
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, Watchdog::class.java))
                    .setPeriodic(15 * 60_000L)
                    .setPersisted(true) // survives reboots
                    .build()
                context.getSystemService(JobScheduler::class.java)?.schedule(job)
            } catch (e: Exception) {
                Log.e("Watchdog", "Could not schedule the watchdog", e)
            }
        }
    }
}
