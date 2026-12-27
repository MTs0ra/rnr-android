// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/** Build 50: periodic (~3 h, survives reboot) deletion of history rows older than 24 h, so cleanup happens even while the app is closed. */
class HistoryPurgeJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        HistoryStore.purge(this)
        return false // done, no background work left
    }

    override fun onStopJob(params: JobParameters?) = false

    companion object {
        const val JOB_ID = 5001

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(JOB_ID) != null) return
            js.schedule(JobInfo.Builder(JOB_ID, ComponentName(ctx, HistoryPurgeJob::class.java))
                .setPeriodic(3L * 3600 * 1000).setPersisted(true).build())
        }
    }
}
