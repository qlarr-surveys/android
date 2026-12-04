package com.qlarr.app.business.survey

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkRequest.Companion.MIN_BACKOFF_MILLIS
import androidx.work.workDataOf
import java.time.Duration

interface BackgroundSync {

    /**
     * A non-null [triggerId] marks a user-triggered sync: its failure is reported as [com.qlarr.app.AppEvent.SyncFailed].
     * Without one the sync is implicit and fails silently.
     */
    fun startSurveySync(triggerId: String? = null)
}

class BackgroundSyncImpl(private val workManager: WorkManager) : BackgroundSync {

    override fun startSurveySync(triggerId: String?) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequest.Builder(UploadSurveyWorker::class.java)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.LINEAR, Duration.ofMillis(MIN_BACKOFF_MILLIS))
            .setConstraints(constraints)
            .setInputData(workDataOf(UploadSurveyWorker.KEY_TRIGGER_ID to triggerId))
            .build()
        // An explicit sync must not be swallowed by an implicit one that is already queued or running
        val policy = if (triggerId != null) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        workManager.enqueueUniqueWork("upload_task", policy, workRequest)
    }
}
