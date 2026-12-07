package com.axiel7.anihyou.feature.worker

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.axiel7.anihyou.release.core.source.ExtensionSourceScheduler
import java.util.concurrent.TimeUnit

internal fun extensionSourceRefreshConstraints(): Constraints =
    Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

class WorkManagerExtensionSourceScheduler(
    private val workManager: WorkManager,
) : ExtensionSourceScheduler {
    override fun scheduleRefresh() {
        val request = OneTimeWorkRequestBuilder<ExtensionSourceRefreshWorker>()
            .setConstraints(extensionSourceRefreshConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .addTag(WORK_NAME)
            .build()
        workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    override fun schedulePeriodic() {
        val request = PeriodicWorkRequestBuilder<ExtensionSourceRefreshWorker>(PERIODIC_HOURS, TimeUnit.HOURS)
            .setConstraints(extensionSourceRefreshConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .addTag(PERIODIC_WORK_NAME)
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    override fun scheduleCatalogRefresh() {
        // Daily at night; the repository decides whether a list is due, so most runs only read a timestamp.
        val request = PeriodicWorkRequestBuilder<ProviderCatalogRefreshWorker>(
            24, TimeUnit.HOURS, CATALOG_FLEX_HOURS, TimeUnit.HOURS)
            .setConstraints(extensionSourceRefreshConstraints())
            .setInitialDelay(delayUntilNight(java.time.ZonedDateTime.now()).toMinutes(), TimeUnit.MINUTES)
            .addTag(CATALOG_WORK_NAME)
            .build()
        workManager.enqueueUniquePeriodicWork(CATALOG_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    companion object {
        const val CATALOG_WORK_NAME = "provider-catalog-refresh"
        const val CATALOG_FLEX_HOURS = 3L
        /** The flex window of the first run starts at 02:00 local time; a periodic run lands within its last hours. */
        internal fun delayUntilNight(now: java.time.ZonedDateTime): java.time.Duration {
            var start = now.toLocalDate().atTime(2, 0).atZone(now.zone)
            if (!start.isAfter(now)) start = start.plusDays(1)
            return java.time.Duration.between(now, start)
        }
        const val WORK_NAME = "extension-source-refresh"
        const val PERIODIC_WORK_NAME = "extension-source-refresh-periodic"
        const val PERIODIC_HOURS = 6L
        const val BACKOFF_MINUTES = 15L
    }
}
