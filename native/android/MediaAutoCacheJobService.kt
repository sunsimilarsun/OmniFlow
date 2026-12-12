package dev.omniflow.omniflow

import android.app.job.JobParameters
import android.app.job.JobService

/** Restores only user-created pending preparation; it never invents downloads at boot. */
class MediaAutoCacheJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        MediaAutoCache.recover(applicationContext) { retry -> jobFinished(params, retry) }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}
