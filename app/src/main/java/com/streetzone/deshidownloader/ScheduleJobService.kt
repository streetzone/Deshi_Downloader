package com.streetzone.deshidownloader

import android.app.job.JobParameters
import android.app.job.JobService
import kotlin.concurrent.thread

/** Runs scheduled downloads in the background when time and network constraints are met. */
class ScheduleJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        Engine.init(applicationContext)
        thread(isDaemon = true) {
            try {
                Engine.runDueSchedules()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
