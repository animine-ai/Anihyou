package com.axiel7.anihyou.feature.worker

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.axiel7.anihyou.release.core.api.ExtensionRefreshScheduleRepository
import com.axiel7.anihyou.release.core.api.ExtensionRefreshTrigger
import com.axiel7.anihyou.release.core.api.ExtensionReleaseRefreshScheduler
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One chain of one-time works, no periodic job: every planned slot is its own unique work named by its
 * instant, enqueued with KEEP, so the successor of a running slot never replaces (and never cancels) it.
 * Foreground and process start share one unique work, so they cannot duplicate each other.
 */
class WorkManagerExtensionReleaseRefreshScheduler(
    private val manager: WorkManager,
    private val schedules: ExtensionRefreshScheduleRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Wakes the app at the planned time, also while the phone is idle; the delayed work below is the fallback. */
    private val alarms: DueCheckAlarms = DueCheckAlarms.None,
) : ExtensionReleaseRefreshScheduler {
    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private val slotMutex = Mutex()

    override fun scheduleDue() {
        // Earlier builds ran an hourly periodic Full job; it is replaced by the slot chain below.
        manager.cancelUniqueWork(LEGACY_PERIODIC)
        ensureSlotScheduled()
        ensureBackbone()
        enqueue(AUTO, ExtensionRefreshTrigger.PROCESS_START, ExistingWorkPolicy.KEEP)
    }

    override fun ensureBackbone() {
        scope.launch {
            runCatching {
                // The interval the user chose, but at least the 15 minutes WorkManager allows; the flex window lets the system
                // pick the moment inside its last minutes (the way the library update job of Komikku does).
                val minutes = schedules.schedule.value.interval.minutes.toLong().coerceAtLeast(BACKBONE_MIN_MINUTES)
                val flex = minOf(BACKBONE_FLEX_MINUTES, minutes / 2)
                val request = PeriodicWorkRequestBuilder<ExtensionReleaseRefreshWorker>(minutes, TimeUnit.MINUTES, flex, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    .setInputData(workDataOf(
                        // The same run as a planned slot: every granted role (the freshness windows keep the traffic small),
                        // and it plans the next slot and the alarms again.
                        ExtensionReleaseRefreshWorker.INPUT_TRIGGER to ExtensionRefreshTrigger.SCHEDULED_SLOT.name,
                        ExtensionReleaseRefreshWorker.INPUT_CHAIN to 0,
                    ))
                    .addTag(TAG)
                    .addTag(BACKBONE_TAG)
                    .build()
                // UPDATE changes the job when the interval changed and leaves a running one alone.
                manager.enqueueUniquePeriodicWork(BACKBONE, ExistingPeriodicWorkPolicy.UPDATE, request)
                com.axiel7.anihyou.release.core.log.AppLog.d("worker") { "backbone: periodic refresh every $minutes min (flex $flex min)" }
            }.onFailure { com.axiel7.anihyou.release.core.log.AppLog.w("worker", it) { "the periodic backbone could not be planned" } }
        }
    }

    override fun scheduleForeground() = enqueue(AUTO, ExtensionRefreshTrigger.FOREGROUND, ExistingWorkPolicy.KEEP)

    override fun scheduleNow() = enqueueUserRequest(MANUAL, ExtensionRefreshTrigger.MANUAL)

    override fun schedulePostponements() =
        enqueueUserRequest(POSTPONEMENTS, ExtensionRefreshTrigger.MANUAL_POSTPONEMENTS)

    /**
     * A tap of the user. A run of it that is working right now keeps going (cancelling it would throw its answers away),
     * but one that only waits (for the network, or for its retry after a failure, which grows to hours) is replaced:
     * with KEEP alone every later tap was swallowed by that waiting work and nothing was asked.
     */
    private fun enqueueUserRequest(name: String, trigger: ExtensionRefreshTrigger) {
        scope.launch {
            val running = runCatching {
                manager.getWorkInfosForUniqueWorkFlow(name).first().any { it.state == WorkInfo.State.RUNNING }
            }.getOrDefault(false)
            enqueue(name, trigger, if (running) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE)
        }
    }

    override fun scheduleDeferred(trigger: ExtensionRefreshTrigger, notBefore: Instant, chain: Int) {
        val now = clock.instant()
        // The name carries the time, so a deferral enqueued by a running deferred work is a different work.
        enqueue("$DEFERRED-${notBefore.epochSecond}", trigger, ExistingWorkPolicy.KEEP,
            delay = Duration.between(now, notBefore).coerceAtLeast(Duration.ZERO), chain = chain)
    }

    override fun scheduleDueReleases(times: List<Instant>) {
        val now = clock.instant()
        // One unique work per planned minute: planning the same time again after the next refresh is a no-op (KEEP).
        times.filter { it.isAfter(now) }.forEach { at ->
            enqueue("$DUE_RELEASE-${at.epochSecond}", ExtensionRefreshTrigger.DUE_RELEASE, ExistingWorkPolicy.KEEP,
                delay = Duration.between(now, at), extraTag = DUE_RELEASE_TAG)
            alarms.setDueCheck(at)
        }
        com.axiel7.anihyou.release.core.log.AppLog.i("worker") {
            "due release checks planned: ${times.size}, first=${times.firstOrNull()}"
        }
    }

    override fun ensureSlotScheduled() {
        scope.launch {
            try { slotMutex.withLock { ensureSlot() } } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* the next app start or slot run repairs the chain */ }
        }
    }

    private suspend fun ensureSlot() {
        val schedule = schedules.schedule.value
        val zoneId = zone()
        val now = clock.instant()
        val next = schedule.nextSlotAfter(now, zoneId)
        val slotTag = "$SLOT_TAG_PREFIX${next.epochSecond}"
        enqueue("$SLOT-${next.epochSecond}", ExtensionRefreshTrigger.SCHEDULED_SLOT, ExistingWorkPolicy.KEEP,
            delay = Duration.between(now, next), extraTag = slotTag)
        alarms.setSlot(next)
        // A changed schedule leaves older future slots pending: retire exactly those. A slot that is running
        // or retrying has a slot instant in the past and is never touched.
        manager.getWorkInfosByTagFlow(SLOT_TAG).first().forEach { info ->
            val pending = info.state == WorkInfo.State.ENQUEUED || info.state == WorkInfo.State.BLOCKED
            val instant = info.tags.firstOrNull { it.startsWith(SLOT_TAG_PREFIX) }
                ?.removePrefix(SLOT_TAG_PREFIX)?.toLongOrNull()
            if (pending && instant != null && instant > now.epochSecond && instant != next.epochSecond) {
                manager.cancelWorkById(info.id)
            }
        }
        // One missed slot is made up once: no slot ran since the last planned instant, and it is not too recent.
        val last = schedule.lastSlotAtOrBefore(now, zoneId)
        val lastRun = schedules.lastSlotRun()
        if (lastRun != null && lastRun.isBefore(last) && Duration.between(last, now) >= CATCH_UP_GRACE) {
            enqueue(CATCH_UP, ExtensionRefreshTrigger.SCHEDULED_SLOT, ExistingWorkPolicy.KEEP)
        }
    }

    private fun enqueue(
        name: String, trigger: ExtensionRefreshTrigger, policy: ExistingWorkPolicy,
        delay: Duration = Duration.ZERO, chain: Int = 0, extraTag: String? = null,
    ) {
        com.axiel7.anihyou.release.core.log.AppLog.d("worker") {
            "enqueue release refresh name=$name trigger=$trigger policy=$policy delay=${delay.seconds}s chain=$chain"
        }
        val builder = OneTimeWorkRequestBuilder<ExtensionReleaseRefreshWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInputData(workDataOf(
                ExtensionReleaseRefreshWorker.INPUT_TRIGGER to trigger.name,
                ExtensionReleaseRefreshWorker.INPUT_CHAIN to chain,
            ))
            .addTag(TAG)
        if (trigger == ExtensionRefreshTrigger.SCHEDULED_SLOT) builder.addTag(SLOT_TAG)
        extraTag?.let(builder::addTag)
        if (!delay.isZero) builder.setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
        manager.enqueueUniqueWork(name, policy, builder.build())
    }

    override fun cancel() { manager.cancelAllWorkByTag(TAG) }

    companion object {
        const val TAG = "extension-release-product-refresh"
        const val SLOT_TAG = "$TAG-slot"
        const val SLOT_TAG_PREFIX = "$TAG-slot-at-"
        const val SLOT = "$TAG-slot"
        const val AUTO = "$TAG-auto"
        const val MANUAL = "$TAG-manual"
        const val POSTPONEMENTS = "extension-release-refresh-postponements"
        const val DEFERRED = "$TAG-deferred"
        const val CATCH_UP = "$TAG-catch-up"
        const val DUE_RELEASE = "$TAG-due-release"
        const val DUE_RELEASE_TAG = "$TAG-due-release-tag"
        const val BACKBONE = "$TAG-backbone"
        const val BACKBONE_TAG = "$TAG-backbone-tag"
        const val BACKBONE_MIN_MINUTES = 15L
        const val BACKBONE_FLEX_MINUTES = 15L
        /** The hourly periodic work of earlier builds. */
        const val LEGACY_PERIODIC = "$TAG-periodic"
        /** A missed slot is not made up in the first minutes after it, so a slot that is just late is not doubled. */
        val CATCH_UP_GRACE: Duration = Duration.ofMinutes(15)
    }
}
