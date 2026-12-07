package com.axiel7.anihyou.release.data.extension

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.axiel7.anihyou.release.core.extension.CatalogEntryV1
import com.axiel7.anihyou.release.core.extension.ExtensionId
import com.axiel7.anihyou.release.core.extension.NavigationCapability
import com.axiel7.anihyou.release.core.extension.NavigationContextV1
import com.axiel7.anihyou.release.core.extension.NavigationSeasonOutputV1
import com.axiel7.anihyou.release.core.extension.NavigationTargetKind
import com.axiel7.anihyou.release.core.extension.ProviderId
import com.axiel7.anihyou.release.core.extension.ProviderNavigationTargetV1
import com.axiel7.anihyou.release.core.navigation.AniListReleaseBasis
import com.axiel7.anihyou.release.core.navigation.CatalogRefreshResult
import com.axiel7.anihyou.release.core.navigation.ExternalNavigationLauncher
import com.axiel7.anihyou.release.core.navigation.NavigationMediaHint
import com.axiel7.anihyou.release.core.navigation.NavigationProvider
import com.axiel7.anihyou.release.core.navigation.NavigationUnavailableReason
import com.axiel7.anihyou.release.core.navigation.ProviderNavigationGateway
import com.axiel7.anihyou.release.core.navigation.ProviderNavigationResult
import com.axiel7.anihyou.release.core.navigation.SeriesCatalogMatch
import com.axiel7.anihyou.release.core.source.AddExtensionSourceResult
import com.axiel7.anihyou.release.core.source.ExtensionProductPolicyRepository
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import com.axiel7.anihyou.release.core.source.ExtensionSource
import com.axiel7.anihyou.release.core.source.ExtensionSourceRepository
import com.axiel7.anihyou.release.data.db.ReleaseDatabase
import com.axiel7.anihyou.release.data.repository.RoomReleaseReconciliationRepository
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProviderSeriesCatalogNavigationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val key = ExtensionSelectionKey("source-a", "de.aniworld", "publisher-a", "aniworld")
    private lateinit var directory: File
    private lateinit var database: ReleaseDatabase
    private val clock = MutableClock(Instant.parse("2026-12-01T03:00:00Z"))

    @Before fun setUp() {
        directory = Files.createTempDirectory("series-catalog").toFile()
        database = Room.inMemoryDatabaseBuilder(context, ReleaseDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    private val catalogEntries = listOf(
        CatalogEntryV1("attack-on-titan", "Attack on Titan", listOf("shingeki no kyojin")),
        CatalogEntryV1("frieren-beyond-journeys-end", "Frieren: Beyond Journey's End", listOf("sousou no frieren")),
        CatalogEntryV1("monogatari", "Monogatari", listOf("bakemonogatari")),
        CatalogEntryV1("bakemonogatari", "Bakemonogatari", emptyList()),
    )

    @Test fun `on demand loads are limited to every four hours and survive a restart`() = runBlocking {
        val gateway = FakeGateway(key, catalogEntries)
        val catalog = ProviderSeriesCatalog(directory, gateway, clock)
        val provider = gateway.providers().single()
        assertEquals(CatalogRefreshResult.REFRESHED, catalog.refresh(provider, onDemand = true))
        assertEquals(CatalogRefreshResult.TOO_SOON, catalog.refresh(provider, onDemand = true))
        clock.advance(Duration.ofHours(4))
        assertEquals(CatalogRefreshResult.REFRESHED, catalog.refresh(provider, onDemand = true))
        assertEquals(2, gateway.catalogCalls)
        val reopened = ProviderSeriesCatalog(directory, gateway, clock)
        assertEquals(catalogEntries, reopened.state(key).entries)
        assertEquals(CatalogRefreshResult.TOO_SOON, reopened.refresh(provider, onDemand = true))
    }

    @Test fun `automatic loads are monthly and retry the next day after a failure`() = runBlocking {
        val gateway = FakeGateway(key, null)
        val catalog = ProviderSeriesCatalog(directory, gateway, clock)
        val provider = gateway.providers().single()
        assertEquals(CatalogRefreshResult.FAILED, catalog.refresh(provider, onDemand = false))
        assertTrue(catalog.state(key).failed)
        clock.advance(Duration.ofHours(23))
        assertEquals(CatalogRefreshResult.TOO_SOON, catalog.refresh(provider, onDemand = false))
        clock.advance(Duration.ofHours(1))
        gateway.entries = catalogEntries
        assertEquals(CatalogRefreshResult.REFRESHED, catalog.refresh(provider, onDemand = false))
        assertFalse(catalog.state(key).failed)
        clock.advance(Duration.ofDays(29))
        assertEquals(CatalogRefreshResult.TOO_SOON, catalog.refresh(provider, onDemand = false))
        clock.advance(Duration.ofDays(1))
        assertEquals(CatalogRefreshResult.REFRESHED, catalog.refresh(provider, onDemand = false))
        assertEquals(3, gateway.catalogCalls)
    }

    @Test fun `a title missing from the list loads it again once and then reports it`() = runBlocking {
        val gateway = FakeGateway(key, catalogEntries)
        val catalog = ProviderSeriesCatalog(directory, gateway, clock)
        val provider = gateway.providers().single()
        val missing = NavigationMediaHint(listOf("Unknown Title"))
        assertEquals(SeriesLookup.Match(SeriesCatalogMatch.NotFound), catalog.lookup(provider, missing))
        assertEquals(1, gateway.catalogCalls)
        assertEquals(SeriesLookup.Match(SeriesCatalogMatch.NotFound), catalog.lookup(provider, missing))
        assertEquals(1, gateway.catalogCalls)
        val found = catalog.lookup(provider, NavigationMediaHint(listOf("Shingeki no Kyojin"))) as SeriesLookup.Match
        assertEquals("attack-on-titan", (found.match as SeriesCatalogMatch.Found).entry.providerSeriesKey)
        assertEquals(1, gateway.catalogCalls)
    }

    @Test fun `no list at all is unavailable`() = runBlocking {
        val gateway = FakeGateway(key, null)
        val catalog = ProviderSeriesCatalog(directory, gateway, clock)
        assertEquals(SeriesLookup.Unavailable, catalog.lookup(gateway.providers().single(), NavigationMediaHint(listOf("x"))))
    }

    @Test fun `a user's pick is never replaced by an automatic match`() = runBlocking {
        val catalog = ProviderSeriesCatalog(directory, FakeGateway(key, catalogEntries), clock)
        catalog.bind(SeriesBinding(key, 7, "monogatari", byUser = true))
        catalog.bind(SeriesBinding(key, 7, "bakemonogatari", byUser = false))
        assertEquals("monogatari", catalog.binding(key, 7)?.seriesKey)
        catalog.bind(SeriesBinding(key, 7, "bakemonogatari", byUser = true))
        assertEquals("bakemonogatari", ProviderSeriesCatalog(directory, FakeGateway(key, null), clock).binding(key, 7)?.seriesKey)
    }

    private fun product(gateway: FakeGateway, launched: MutableList<String> = mutableListOf()) =
        ExtensionProviderNavigationProductRepository(EmptySourceRepository(),
            FileExtensionProductPolicyRepository(directory) { true }, gateway, FileProviderNavigationStateStore(directory),
            database, RoomReleaseReconciliationRepository(database),
            ExternalNavigationLauncher { launched += it.url; true }, ProviderSeriesCatalog(directory, gateway, clock))

    @Test fun `an old anime opens its series page from the full list`() = runBlocking {
        val gateway = FakeGateway(key, catalogEntries)
        val product = product(gateway)
        val hint = NavigationMediaHint(listOf("Sousou no Frieren", "Frieren: Beyond Journey's End"), 28)
        val ready = product.overview(154587, key, hint) as ProviderNavigationResult.Ready
        assertEquals("https://aniworld.to/anime/frieren-beyond-journeys-end", ready.target.url)
        // The match is kept: no second list is needed.
        product.overview(154587, key, hint) as ProviderNavigationResult.Ready
        assertEquals(1, gateway.catalogCalls)
        // The kept series also serves callers without AniList names.
        assertEquals(ready.target.url, (product.overview(154587, key) as ProviderNavigationResult.Ready).target.url)
    }

    @Test fun `several possible series ask and the pick is kept`() = runBlocking {
        val gateway = FakeGateway(key, catalogEntries)
        val product = product(gateway)
        val hint = NavigationMediaHint(listOf("Bakemonogatari"))
        val choice = product.overview(5081, key, hint) as ProviderNavigationResult.ChooseSeries
        assertEquals(setOf("monogatari", "bakemonogatari"), choice.candidates.map { it.seriesKey }.toSet())
        product.chooseSeries(5081, key, "monogatari")
        val ready = product.overview(5081, key, hint) as ProviderNavigationResult.Ready
        assertEquals("https://aniworld.to/anime/monogatari", ready.target.url)
    }

    @Test fun `a title the list does not have is reported, no list is unavailable`() = runBlocking {
        assertEquals(ProviderNavigationResult.Unavailable(NavigationUnavailableReason.NOT_IN_CATALOG),
            product(FakeGateway(key, catalogEntries)).overview(1, key, NavigationMediaHint(listOf("Nothing Like It"))))
        directory.listFiles()?.forEach { it.deleteRecursively() }
        assertEquals(ProviderNavigationResult.Unavailable(NavigationUnavailableReason.CATALOG_UNAVAILABLE),
            product(FakeGateway(key, null)).overview(1, key, NavigationMediaHint(listOf("Nothing Like It"))))
    }

    @Test fun `watch next learns the named season and opens the exact episode`() = runBlocking {
        val gateway = FakeGateway(key, catalogEntries, seasons = mapOf(1 to 25, 2 to 12, 3 to 22, 4 to 30))
        val product = product(gateway)
        val hint = NavigationMediaHint(listOf("Shingeki no Kyojin Season 3", "Attack on Titan Season 3"), 12, hasPrequel = true)
        val basis = AniListReleaseBasis("FINISHED", 12, null, null)
        // AniList counts 12 episodes but the provider's season 3 has 22 (both cours): no guess, the series page opens.
        val fallback = product.watchNext(104578, 4, basis, hint) as ProviderNavigationResult.Ready
        assertEquals("https://aniworld.to/anime/attack-on-titan", fallback.target.url)
        val exact = product.watchNext(99147, 4, AniListReleaseBasis("FINISHED", 22, null, null),
            hint.copy(totalEpisodes = 22)) as ProviderNavigationResult.Ready
        assertEquals("https://aniworld.to/anime/attack-on-titan/staffel-3/episode-5", exact.target.url)
        assertEquals(listOf(null, 3, null, 3), gateway.seasonRequests)
    }

    @Test fun `watch next for a first season without prequel uses season one`() = runBlocking {
        val gateway = FakeGateway(key, catalogEntries, seasons = mapOf(1 to 28, 2 to 10))
        val hint = NavigationMediaHint(listOf("Sousou no Frieren"), 28, hasPrequel = false)
        val ready = product(gateway).watchNext(154587, 0, AniListReleaseBasis("FINISHED", 28, null, null), hint)
            as ProviderNavigationResult.Ready
        assertEquals("https://aniworld.to/anime/frieren-beyond-journeys-end/staffel-1/episode-1", ready.target.url)
    }

    @Test fun `an unknown prequel never guesses the season`() = runBlocking {
        val gateway = FakeGateway(key, catalogEntries, seasons = mapOf(1 to 28, 2 to 10))
        val hint = NavigationMediaHint(listOf("Sousou no Frieren"), 28, hasPrequel = null)
        val ready = product(gateway).watchNext(154587, 0, AniListReleaseBasis("FINISHED", 28, null, null), hint)
            as ProviderNavigationResult.Ready
        assertEquals("https://aniworld.to/anime/frieren-beyond-journeys-end", ready.target.url)
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = now
        fun advance(duration: Duration) { now += duration }
    }

    private class FakeGateway(
        private val key: ExtensionSelectionKey,
        var entries: List<CatalogEntryV1>?,
        /** Episode count per provider season of every series. */
        private val seasons: Map<Int, Int> = emptyMap(),
    ) : ProviderNavigationGateway {
        var catalogCalls = 0
        val seasonRequests = mutableListOf<Int?>()

        override suspend fun providers() = listOf(NavigationProvider(key, "AniWorld", "a".repeat(64),
            setOf(NavigationCapability.OVERVIEW_NAVIGATION, NavigationCapability.EPISODE_NAVIGATION),
            setOf("aniworld.to"), setOf("DE_SUB", "DE_DUB"), 1))

        override suspend fun catalog(provider: NavigationProvider): List<CatalogEntryV1>? {
            catalogCalls++
            return entries
        }

        override suspend fun season(provider: NavigationProvider, seriesKey: String, season: Int?): NavigationSeasonOutputV1? {
            seasonRequests += season
            if (seasons.isEmpty()) return null
            val shown = season ?: 1
            val count = seasons[shown] ?: return null
            return NavigationSeasonOutputV1(1, seriesKey, seasons.keys.sorted(), shown, (1..count).map(Int::toString))
        }

        override suspend fun dispatch(provider: NavigationProvider, request: NavigationContextV1, generation: String) =
            ProviderNavigationTargetV1(1, ExtensionId.parse(key.extensionId), ProviderId.parse(key.providerId),
                request.targetKind, request.providerSeriesKey, request.sourceSeason, request.providerEpisode, request.track,
                "https://aniworld.to/anime/" + request.providerSeriesKey + (if (request.targetKind == NavigationTargetKind.EPISODE)
                    "/staffel-${request.sourceSeason}/episode-${request.providerEpisode}" else ""),
                request.targetToken, null, emptyList())
    }

    private class EmptySourceRepository : ExtensionSourceRepository {
        override val sources = MutableStateFlow(emptyList<ExtensionSource>()).asStateFlow()
        override val productPolicy: ExtensionProductPolicyRepository? = null
        override suspend fun add(url: String) = AddExtensionSourceResult.InvalidUrl
        override suspend fun setEnabled(sourceId: String, enabled: Boolean) = Unit
        override suspend fun remove(sourceId: String) = Unit
        override suspend fun refresh(sourceId: String) = Unit
        override suspend fun refreshEnabled() = false
        override suspend fun activate(sourceId: String, extensionId: String) = Unit
    }
}
