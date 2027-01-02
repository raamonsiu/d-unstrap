package org.openstrap.app.integrations

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.openstrap.app.OpenStrapApp
import java.util.concurrent.TimeUnit

/** Takes one [Parcel] to its platform once there's internet, and tries again, each time later, while that may help. */
class SendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val parcel = Parcel(inputData.getString(TO) ?: return Result.failure(), inputData.getLong(WORKOUT, 0))
        val outbox = (applicationContext as OpenStrapApp).container.outbox
        return if (outbox.deliver(parcel, lastTry = runAttemptCount >= RETRIES)) Result.retry() else Result.success()
    }

    companion object {
        private const val TO = "to"
        private const val WORKOUT = "workout"

        /** The waits double from [WAIT_S], so these take about four hours: past any limit a platform sets by the hour. */
        private const val RETRIES = 9
        private const val WAIT_S = 30L

        /** Queues [parcel]. When it's queued already, [anew] starts it over and otherwise it stays as it is. */
        fun enqueue(context: Context, parcel: Parcel, anew: Boolean) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "send_${parcel.to}_${parcel.workout}", if (anew) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<SendWorker>()
                    .setInputData(workDataOf(TO to parcel.to, WORKOUT to parcel.workout))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WAIT_S, TimeUnit.SECONDS)
                    .build(),
            )
        }
    }
}
