package com.axiel7.anihyou.release.data.aniworld

import com.axiel7.anihyou.release.core.model.CanonicalReleaseIdentity
import com.axiel7.anihyou.release.core.model.Installment
import com.axiel7.anihyou.release.core.model.ReleaseEvidence
import com.axiel7.anihyou.release.core.model.ReleasePhase
import com.axiel7.anihyou.release.core.sync.DirectTargetSelectionPolicy
import com.axiel7.anihyou.release.core.sync.DirectTargetCandidate
import com.axiel7.anihyou.release.data.db.CanonicalReleaseProjectionEntity
import com.axiel7.anihyou.release.data.db.ReleaseReconciliationMapper
import com.axiel7.anihyou.release.data.db.RequestStateEntity
import java.time.Instant

/** Resolves only exact, committed V3 projections with matching stored AniWorld provenance. */
internal object AniWorldDirectTargetResolver {
    fun resolveMapped(
        row: CanonicalReleaseProjectionEntity,
        evidence: List<ReleaseEvidence>,
        requestState: RequestStateEntity?,
        now: Instant,
        /**
         * The navigation seasons the source bound for a series slug. A row seen only on the calendar page has no episode
         * link and so no navigation season of its own; without this it could never be checked on its episode page, and an
         * episode whose release fell out of the released-episodes list while the app was closed stayed unconfirmed for good.
         */
        boundNavigationSeasons: (slug: String) -> Set<Int> = { emptySet() },
    ): DirectTargetCandidate? {

        val identity = CanonicalReleaseIdentity.decode(row.projectionKey) ?: return null
        val state = runCatching { ReleaseReconciliationMapper.state(row) }.getOrNull() ?: return null
        val hasOpenConflict = state.conflicts.any { it.open }
        if (state.phase == ReleasePhase.RELEASED && !hasOpenConflict) return null
        val forecast = state.forecastAt
        if (forecast != null && forecast.isAfter(now.plusSeconds(24 * 60 * 60))) return null
        // A release long past that no list and no page proved is history; it is not asked for again and again.
        if (forecast != null && forecast.isBefore(now.minus(BACKFILL_HORIZON))) return null

        val exactEvidence = evidence.filter { item ->
            item.sourceType.isAniWorld &&
                CanonicalReleaseIdentity.from(item)?.key == identity.key &&
                item.siteIdentifier?.canonicalSeriesPath == identity.seriesPath &&
                item.sourceSeason == identity.sourceSeason && item.languageTrack == identity.track
        }
        val providerSeriesKeys = exactEvidence.mapNotNull { it.siteIdentifier?.slug }.distinct()
        if (providerSeriesKeys.size != 1) return null
        val observedSeasons = exactEvidence.mapNotNull { it.navigationSeason }.distinct()
        // Only the calendar named the episode: its source season is the page season when the source bound exactly that
        // season of this series (the same rule the calendar uses to show the row under its AniList entry).
        val navigationSeasons = observedSeasons.ifEmpty {
            val sourceSeason = identity.sourceSeason
            if (identity.installment is Installment.Episode && sourceSeason != null &&
                sourceSeason in boundNavigationSeasons(providerSeriesKeys.single())
            ) listOf(sourceSeason) else emptyList()
        }
        if (identity.installment is Installment.Episode && navigationSeasons.size != 1) return null
        val episode = identity.installment as? Installment.Episode ?: return null
        if (episode.fraction != null || navigationSeasons.singleOrNull()?.let { it in 1..9999 } != true) return null
        val selectionKey = DirectTargetSelectionPolicy.mappedCoordinateKey(
            providerSeriesKeys.single(), navigationSeasons.single(), episode.number) ?: return null
        val attempt = requestState?.lastAttemptAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val first = requestState?.firstEligibleAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?: state.latestCompletedAt ?: now
        val next = requestState?.nextEligibleAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val priority = when {
            hasOpenConflict -> 0
            forecast != null && !forecast.isAfter(now) -> 1
            else -> 2
        }
        return DirectTargetCandidate(
            canonicalUrl = selectionKey,
            exactTargetKey = identity.key,
            tracks = setOf(identity.track.name),
            priority = priority,
            firstEligibleAt = first,
            lastAttemptAt = attempt,
            nextEligibleAt = next,
            providerSeriesKey = providerSeriesKeys.single(),
            navigationSeason = navigationSeasons.singleOrNull(),
        )
    }

    /** How far back an unconfirmed release is still checked on its episode page. */
    val BACKFILL_HORIZON: java.time.Duration = java.time.Duration.ofDays(28)
}
