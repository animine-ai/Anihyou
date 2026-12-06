package com.axiel7.anihyou.release.data.aniworld

import com.axiel7.anihyou.release.core.api.AniWorldShadowPollStore
import com.axiel7.anihyou.release.core.api.ShadowGenerationManifest
import com.axiel7.anihyou.release.core.api.ShadowGenerationSnapshot
import com.axiel7.anihyou.release.core.api.ShadowGenerationToken
import com.axiel7.anihyou.release.core.api.ShadowRequestOutcome
import com.axiel7.anihyou.release.core.api.ShadowRequestReservation
import com.axiel7.anihyou.release.core.api.ShadowRunMetrics
import com.axiel7.anihyou.release.core.model.AniWorldSiteIdentifier
import com.axiel7.anihyou.release.core.model.CanonicalReleaseIdentity
import com.axiel7.anihyou.release.core.model.ConfidenceVector
import com.axiel7.anihyou.release.core.model.CompletedObservationCycle
import com.axiel7.anihyou.release.core.model.Installment
import com.axiel7.anihyou.release.core.model.LanguageTrack
import com.axiel7.anihyou.release.core.model.ReleaseEvidence
import com.axiel7.anihyou.release.core.model.ReleaseEvidenceType
import com.axiel7.anihyou.release.core.model.ReleaseSourceType
import com.axiel7.anihyou.release.core.model.ScheduleCondition
import com.axiel7.anihyou.release.core.state.ShadowComparison
import com.axiel7.anihyou.release.core.sync.DirectTargetCandidate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWorldExtensionTargetSourceTest {
    private val now = Instant.parse("2026-09-29T08:00:00Z")

    private val evidence = ReleaseEvidence(
        id = "fixture-evidence",
        sourceType = ReleaseSourceType.ANIWORLD_CALENDAR,
        sourceUrl = "https://aniworld.to/animekalender",
        sourceHash = "fixture-hash",
        parserVersion = "aniworld-v3",
        observedAt = now,
        sourceReportedAt = now.plusSeconds(3600),
        approximateTime = false,
        siteIdentifier = AniWorldSiteIdentifier(
            slug = "v3-target-series",
            firstSeenAt = now,
            lastValidatedAt = now,
            sourceHash = "fixture-hash",
            parserVersion = "aniworld-v3",
        ),
        sourceSeason = 1,
        navigationSeason = 2,
        installment = Installment.Episode(5),
        languageTrack = LanguageTrack.DE_SUB,
        evidenceType = ReleaseEvidenceType.FORECAST,
        scheduleCondition = ScheduleCondition.UNKNOWN,
        confidence = ConfidenceVector(1.0, 1.0, 1.0, 1.0, 1.0),
    )

    @Test
    fun eligibleCanonicalDirectTargetPassesCoordinatesWithoutHostProviderUrl() = runBlocking {
        val key = CanonicalReleaseIdentity.from(evidence)!!.key
        val url = "mapped-direct-v1:" + "a".repeat(64)
        val candidate = DirectTargetCandidate(
            canonicalUrl = url,
            exactTargetKey = key,
            tracks = setOf(LanguageTrack.DE_SUB.name),
            priority = 1,
            firstEligibleAt = now.minusSeconds(60),
            lastAttemptAt = null,
            nextEligibleAt = null,
            providerSeriesKey = "v3-target-series",
            navigationSeason = 2,
        )
        val source = AniWorldExtensionTargetSource(
            pollStore = PollStore(candidate),
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

        val actual = source.targets().single()
        assertEquals(key, actual.canonicalKey)
        assertEquals("v3-target-series", actual.target.providerSeriesKey)
        assertNull(actual.target.providerUrl)
        assertEquals(1, actual.target.sourceSeason)
        assertEquals(2, actual.target.navigationSeason)
        assertEquals("5", actual.target.installment.number)
        assertEquals("EPISODE", actual.target.installment.kind.name)
        assertEquals("DE_SUB", actual.target.track.name)
        assertTrue(actual.target.targetToken.startsWith("aw-target-v1-"))
    }

    @Test
    fun dualTrackSelectionFitsFourLogicalRequestsAndKeepsOldestCoordinate() = runBlocking {
        val candidates = (1..5).flatMap { episode ->
            listOf(LanguageTrack.DE_SUB, LanguageTrack.DE_DUB).map { track ->
                val key = CanonicalReleaseIdentity.from(evidence.copy(
                    installment = Installment.Episode(episode), languageTrack = track,
                ))!!.key
                DirectTargetCandidate(
                    canonicalUrl = "mapped-coordinate-$episode", exactTargetKey = key,
                    tracks = setOf(track.name), priority = if (episode == 5) 2 else 0,
                    firstEligibleAt = now.minusSeconds(60),
                    lastAttemptAt = if (episode == 5) null else now.minusSeconds(10),
                    nextEligibleAt = null, providerSeriesKey = "v3-target-series", navigationSeason = 2,
                )
            }
        }
        val targets = AniWorldExtensionTargetSource(
            PollStore(candidates), Clock.fixed(now, ZoneOffset.UTC),
        ).targets()
        assertEquals(4, targets.size)
        assertEquals(4, targets.map { it.target.targetToken }.distinct().size)
        val episodes = targets.groupBy { it.target.installment.number }
        assertEquals(2, episodes.size)
        assertTrue("5" in episodes)
        episodes.values.forEach { tracks ->
            assertEquals(setOf("DE_SUB", "DE_DUB"), tracks.map { it.target.track.name }.toSet())
            assertTrue(tracks.all { it.target.providerUrl == null })
        }
    }

    /**
     * Six open episodes and four places per run: the places rotate by when the host last asked each target. Before, the
     * store never learned of extension runs, so the same four oldest episodes were chosen again and again and the newer
     * ones of the day were never checked on their page.
     */
    @Test
    fun theFourPlacesRotateThroughEveryOpenEpisodeInsteadOfAskingTheSameOldestAgain() = runBlocking {
        val keys = (1..6).associateWith { episode ->
            CanonicalReleaseIdentity.from(evidence.copy(installment = Installment.Episode(episode)))!!.key
        }
        val candidates = keys.map { (episode, key) ->
            DirectTargetCandidate(
                canonicalUrl = "mapped-coordinate-$episode", exactTargetKey = key, tracks = setOf("DE_SUB"), priority = 1,
                // The older the episode, the earlier it became eligible: without rotation 1 to 4 would always win.
                firstEligibleAt = now.minusSeconds(3600L * (10 - episode)),
                lastAttemptAt = null, nextEligibleAt = null, providerSeriesKey = "v3-target-series", navigationSeason = 2,
            )
        }
        val asked = mutableMapOf<String, Instant>()
        val hints = com.axiel7.anihyou.release.data.extension.ExtensionTargetSelectionHints { wanted ->
            asked.filterKeys { it in wanted }
        }
        val source = AniWorldExtensionTargetSource(PollStore(candidates), Clock.fixed(now, ZoneOffset.UTC))
        val first = source.targets(hints).mapNotNull { it.target.installment.number }
        assertEquals(listOf("1", "2", "3", "4"), first.sorted())
        first.forEach { asked[keys.getValue(it.toInt())] = now.minusSeconds(60) }
        val second = source.targets(hints).mapNotNull { it.target.installment.number }
        assertTrue("the two that waited come now: $second", second.containsAll(listOf("5", "6")))
    }

    /** A user who wants only SUB does not lose places of the four to DUB targets that would be dropped afterwards. */
    @Test
    fun targetsOfUnwantedTracksDoNotTakeAPlace() = runBlocking {
        val candidates = (1..4).flatMap { episode ->
            listOf(LanguageTrack.DE_DUB, LanguageTrack.DE_SUB).map { track ->
                val key = CanonicalReleaseIdentity.from(evidence.copy(
                    installment = Installment.Episode(episode), languageTrack = track,
                ))!!.key
                DirectTargetCandidate(
                    canonicalUrl = "mapped-coordinate-$episode", exactTargetKey = key,
                    tracks = setOf(track.name), priority = 1, firstEligibleAt = now.minusSeconds(60),
                    lastAttemptAt = null, nextEligibleAt = null, providerSeriesKey = "v3-target-series", navigationSeason = 2,
                )
            }
        }
        val targets = AniWorldExtensionTargetSource(PollStore(candidates), Clock.fixed(now, ZoneOffset.UTC))
            .targets(com.axiel7.anihyou.release.data.extension.ExtensionTargetSelectionHints(tracks = setOf("DE_SUB")))
        assertEquals(listOf("1", "2", "3", "4"), targets.mapNotNull { it.target.installment.number }.sorted())
        assertTrue(targets.all { it.target.track.name == "DE_SUB" })
    }

    private class PollStore(private val candidates: List<DirectTargetCandidate>) : AniWorldShadowPollStore {
        constructor(candidate: DirectTargetCandidate) : this(listOf(candidate))
        override suspend fun eligibleDirectTargets(now: Instant): List<DirectTargetCandidate> = error("legacy route path must not run")
        override suspend fun eligibleMappedDirectTargets(now: Instant) = candidates
        override suspend fun shadowComparison(now: Instant): ShadowComparison = error("unused")
        override suspend fun beginGeneration(manifest: ShadowGenerationManifest, candidateSnapshotDigest: String): Boolean = error("unused")
        override suspend fun currentGeneration(token: ShadowGenerationToken): ShadowGenerationSnapshot? = error("unused")
        override suspend fun reserveRequest(token: ShadowGenerationToken, role: String, rootUrl: String,
            requestUrl: String, now: Instant): ShadowRequestReservation? = error("unused")
        override suspend fun completeRequest(reservation: ShadowRequestReservation, outcome: ShadowRequestOutcome) = error("unused")
        override suspend fun commitGeneration(token: ShadowGenerationToken, cycle: CompletedObservationCycle,
            metrics: ShadowRunMetrics): Boolean = error("unused")
        override suspend fun abortGeneration(token: ShadowGenerationToken, reason: String, now: Instant,
            metrics: ShadowRunMetrics) = error("unused")
    }
}
