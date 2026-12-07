package com.axiel7.anihyou.feature.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.axiel7.anihyou.release.core.log.AppLog
import com.axiel7.anihyou.release.core.navigation.ProviderNavigationProductRepository
import kotlinx.coroutines.CancellationException

/**
 * Loads a provider's full series list when it is due: once a month, and after a failed attempt again the next night until
 * it works. The policy lives in the repository; this run only asks it.
 */
class ProviderCatalogRefreshWorker(
    context: Context,
    params: WorkerParameters,
    private val repository: ProviderNavigationProductRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        try {
            repository.refreshDueCatalogs()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The failed attempt is recorded, so the next nightly run tries again.
            AppLog.w("worker", error) { "catalog refresh failed" }
        }
        return Result.success()
    }
}
