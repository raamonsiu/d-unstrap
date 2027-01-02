package org.openstrap.app.integrations

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.openstrap.app.OpenStrapApp
import java.util.concurrent.TimeUnit

/** Runs [AutoSend.check] when a workout's time to go has come. */
class AutoSendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as OpenStrapApp).container.autoSend.check()
        return Result.success()
    }

    companion object {
        /** Past the time itself, so a clock put right by a second or two doesn't make it early. */
        private const val SPARE_S = 10L

        /** Queues a check in [seconds], once for each time [at], so a check that queues the next never ends itself. */
        fun enqueue(context: Context, at: Long, seconds: Long) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "auto_send_$at", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<AutoSendWorker>().setInitialDelay(seconds + SPARE_S, TimeUnit.SECONDS).build(),
            )
        }
    }
}
