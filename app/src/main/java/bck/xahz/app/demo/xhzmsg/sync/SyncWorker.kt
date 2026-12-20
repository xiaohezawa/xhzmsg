package bck.xahz.app.demo.xhzmsg.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import bck.xahz.app.demo.xhzmsg.XhzApp
import java.util.concurrent.TimeUnit

/** 后台定时补同步。系统允许的最小周期就是 15 分钟，正好够用。 */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val app = applicationContext as? XhzApp ?: return Result.success()
        val container = app.container
        return runCatching {
            val report = BackgroundSync(
                container.messageStore,
                container.relayConfig,
                container.identity,
                container.archive
            ).runOnce(25_000L)
            if (report.relaysOk > 0) Result.success() else Result.retry()
        }.getOrElse { Result.retry() }
    }

    companion object {
        private const val WORK_NAME = "xhzmsg-periodic-sync"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequest.Builder(SyncWorker::class.java, 15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request
            )
        }
    }
}
