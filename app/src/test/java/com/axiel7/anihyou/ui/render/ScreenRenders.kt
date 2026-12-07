package com.axiel7.anihyou.ui.render

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import com.axiel7.anihyou.core.ui.theme.AniHyouTheme
import com.axiel7.anihyou.feature.calendar.PostponementMediaMetadata
import com.axiel7.anihyou.feature.calendar.PostponementsUiState
import com.axiel7.anihyou.feature.calendar.PostponementsViewContent
import com.axiel7.anihyou.feature.settings.source.ExtensionDataSourcePreferences
import com.axiel7.anihyou.feature.settings.source.matching.MatchingManagementEvent
import com.axiel7.anihyou.feature.settings.source.matching.MatchingManagementScreen
import com.axiel7.anihyou.feature.settings.source.matching.MatchingManagementState
import com.axiel7.anihyou.release.core.api.EpisodeRulesUpdateStatus
import com.axiel7.anihyou.release.core.api.ManagedMapping
import com.axiel7.anihyou.feature.settings.source.matching.MappingAction
import com.axiel7.anihyou.release.core.api.MappingPage
import com.axiel7.anihyou.release.core.api.MappingScope
import com.axiel7.anihyou.release.core.api.MappingSourceFacet
import com.axiel7.anihyou.feature.settings.source.matching.MappingTarget
import com.axiel7.anihyou.release.core.api.UnmatchedSeries
import com.axiel7.anihyou.release.core.api.UnmatchedSuggestion
import com.axiel7.anihyou.feature.settings.source.ExtensionSourcesEvent
import com.axiel7.anihyou.feature.settings.source.ExtensionSourcesSettingsSection
import com.axiel7.anihyou.feature.settings.source.ExtensionSourcesUiState
import com.axiel7.anihyou.release.core.api.ExtensionPostponementNotice
import com.axiel7.anihyou.release.core.extension.ObservationInstallmentKind
import com.axiel7.anihyou.release.core.extension.ObservationScheduleMarker
import com.axiel7.anihyou.release.core.extension.ObservationTrack
import com.axiel7.anihyou.release.core.source.ExtensionPreferences
import com.axiel7.anihyou.release.core.source.ExtensionProductPolicy
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import com.axiel7.anihyou.release.core.source.ExtensionSource
import com.axiel7.anihyou.release.core.source.ExtensionSourceStatus
import com.axiel7.anihyou.release.core.source.SourceExtension
import java.io.File
import java.time.Duration
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Local renders of the reworked screens, drawn by Robolectric's native graphics into app/build/ui-render. They need no
 * device, emulator or CI: run `./gradlew :app:testFossDebugUnitTest --tests '*ScreenRenders*'` and look at the PNGs.
 * They assert nothing about pixels; they exist to look at a change before it ships.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "de-rDE-w411dp-h1400dp-xhdpi")
class ScreenRenders {
    @get:Rule val compose = createComposeRule()

    private val now: Instant = Instant.now()

    private fun render(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            AniHyouTheme(darkTheme = dark, dynamicColor = false) {
                // A Surface like the app's scaffold gives: background and content colors as on the device.
                androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize()) { content() }
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val directory = File("build/ui-render").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ---- Schedule changes

    private fun notice(
        title: String, episode: Int, marker: ObservationScheduleMarker, media: Int?, raw: String?,
        track: ObservationTrack = ObservationTrack.DE_SUB, seen: Duration = Duration.ofDays(3), gone: Duration? = null,
    ) = ExtensionPostponementNotice(
        title = title, sourceSeason = 1, navigationSeason = 1, installmentNumber = episode.toString(), track = track,
        marker = marker, rawText = raw, providerSeriesKey = null, mediaId = media,
        installmentKind = ObservationInstallmentKind.EPISODE,
        firstSeenAt = now.minus(seen), goneAt = gone?.let { now.minus(it) },
    )

    private val postponements = PostponementsUiState(
        notices = listOf(
            notice("Kaiju No. 8", 7, ObservationScheduleMarker.POSTPONED, 1, "S01 E07 📅 23.11.2026 ▼ 07.12.2026 (sub)",
                seen = Duration.ofHours(5)),
            notice("Kaiju No. 8", 7, ObservationScheduleMarker.POSTPONED, 1, "S01 E07 📅14.12.2026 ▼ 28.12.2026 (dub)",
                track = ObservationTrack.DE_DUB),
            notice("Frieren", 12, ObservationScheduleMarker.RESCHEDULED, 2, "S01 E12 📅 19.12.2026 ▲ 12.12.2026 (sub)"),
            notice("Dandadan", 3, ObservationScheduleMarker.CANCELLED, 3, "Fällt diese Woche aus", track = ObservationTrack.DE_DUB),
            notice("The Seven Knights", 11, ObservationScheduleMarker.POSTPONED, null, "S01 E11 (sub+dub) 📅12.12.2026 ▼ 19.12.2026"),
            notice("The Seven Knights", 11, ObservationScheduleMarker.POSTPONED, null, "S01 E11 (sub+dub) 📅12.12.2026 ▼ 19.12.2026",
                track = ObservationTrack.DE_DUB),
        ),
        history = listOf(
            notice("Solo Leveling", 9, ObservationScheduleMarker.POSTPONED, 4, "S01 E09 📅 22.11.2026 ▼ 29.11.2026 (sub)",
                seen = Duration.ofDays(12), gone = Duration.ofDays(2)),
        ),
        observedAt = now.minusSeconds(7 * 60),
        metadata = mapOf(
            1 to PostponementMediaMetadata("Kaiju No. 8 Season 2", null, false),
            2 to PostponementMediaMetadata("Frieren: Beyond Journey's End", null, false),
            3 to PostponementMediaMetadata("Dandadan", null, false),
            4 to PostponementMediaMetadata("Solo Leveling Season 2", null, false),
        ),
        totalNotices = 6,
        markerCounts = mapOf(
            ObservationScheduleMarker.POSTPONED to 4,
            ObservationScheduleMarker.RESCHEDULED to 1,
            ObservationScheduleMarker.CANCELLED to 1,
        ),
    )

    @Test fun postponementsLight() = render("postponements-light") { PostponementsViewContent(postponements) }

    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    @Test fun postponementsEnglish() = render("postponements-en") { PostponementsViewContent(postponements) }

    @Test fun postponementsDark() = render("postponements-dark", dark = true) { PostponementsViewContent(postponements) }

    @Test fun postponementsSearchWithoutResults() = render("postponements-search-empty") {
        PostponementsViewContent(PostponementsUiState(query = "xyz", totalNotices = 4, observedAt = now.minusSeconds(3600)))
    }

    @Test fun postponementsRefreshTimedOut() = render("postponements-timeout") {
        PostponementsViewContent(postponements.copy(refreshTimedOut = true))
    }

    // ---- Extensions

    private val activeKey = ExtensionSelectionKey("src-1", "de.aniworld", "kiyori", "aniworld")
    private val source = ExtensionSource(
        id = "src-1", url = "https://raw.githubusercontent.com/kiyori/extensions/main/index.json", origin = "user",
        enabled = true, status = ExtensionSourceStatus.UPDATE_AVAILABLE, lastAttemptAt = now.minusSeconds(25 * 60),
        extensions = listOf(
            SourceExtension("de.aniworld", "AniWorld", "1.4.0", "a".repeat(64), 7, listOf("CALENDAR", "RECENT", "DIRECT",
                "POSTPONEMENT", "EPISODE_NAVIGATION"), installedVersion = "1.4.0", installedDigest = "a".repeat(64),
                activationAllowed = true, publisherId = "kiyori", providerId = "aniworld"),
            SourceExtension("de.serienstream", "SerienStream", "2.1.0", "b".repeat(64), 3, listOf("EPISODE_NAVIGATION"),
                installedVersion = "2.0.3", installedDigest = "c".repeat(64), updateAvailable = true, activationAllowed = true,
                publisherId = "kiyori", providerId = "serienstream", latestAvailableVersion = "2.1.0"),
            SourceExtension("de.anicloud", "AniCloud", "0.9.0", "d".repeat(64), 1, listOf("CALENDAR"),
                activationAllowed = true, publisherId = "kiyori", providerId = "anicloud"),
        ),
    )
    private val extensions = ExtensionSourcesUiState(
        sources = listOf(source), canEditProductPolicy = true, releaseNotificationsEnabled = true,
        productPolicy = ExtensionProductPolicy(activeReleaseSource = activeKey,
            preferences = mapOf(activeKey to ExtensionPreferences.forTracks(setOf("DE_SUB", "DE_DUB")))),
    )

    private val noEvents = object : ExtensionSourcesEvent {
        override fun onUrlChanged(value: String) = Unit
        override fun addSource() = Unit
        override fun setEnabled(sourceId: String, enabled: Boolean) = Unit
        override fun removeSource(sourceId: String) = Unit
        override fun refreshSource(sourceId: String) = Unit
        override fun activate(sourceId: String, extensionId: String) = Unit
        override fun selectActiveSource(key: ExtensionSelectionKey?) = Unit
        override fun selectNavigationProvider(key: ExtensionSelectionKey?) = Unit
        override fun setPreferences(key: ExtensionSelectionKey, preferences: ExtensionPreferences) = Unit
        override fun clearActionFailure() = Unit
    }

    @Composable private fun Scrolling(content: @Composable () -> Unit) =
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { content() }

    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    @Test fun manageExtensionsEnglish() = render("extensions-manage-en") {
        Scrolling { ExtensionSourcesSettingsSection(extensions, noEvents) }
    }

    @Test fun manageExtensionsLight() = render("extensions-manage-light") {
        Scrolling { ExtensionSourcesSettingsSection(extensions, noEvents) }
    }

    @Test fun manageExtensionsDark() = render("extensions-manage-dark", dark = true) {
        Scrolling { ExtensionSourcesSettingsSection(extensions.copy(actionFailed = true), noEvents) }
    }

    private val heldBack = extensions.copy(sources = listOf(source.copy(extensions = listOf(
        SourceExtension("de.aniworld", "AniWorld", "1.0.6", "a".repeat(64), 87, listOf("CALENDAR", "RECENT", "DIRECT",
            "POSTPONEMENT", "EPISODE_NAVIGATION"), activationAllowed = false, publisherId = "kiyori", providerId = "aniworld",
            latestAvailableVersion = "1.0.6", retryAvailable = true,
            lastUpdateFailure = com.axiel7.anihyou.release.core.source.ExtensionUpdateFailure.SMOKE),
    ))))

    @Test fun manageExtensionsRetry() = render("extensions-manage-retry") {
        Scrolling { ExtensionSourcesSettingsSection(heldBack, noEvents) }
    }

    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    @Test fun manageExtensionsRetryEnglish() = render("extensions-manage-retry-en") {
        Scrolling { ExtensionSourcesSettingsSection(heldBack, noEvents) }
    }

    @Test fun manageExtensionsEmpty() = render("extensions-manage-empty") {
        Scrolling { ExtensionSourcesSettingsSection(ExtensionSourcesUiState(), noEvents) }
    }

    @Test fun dataSourceLight() = render("extensions-data-source-light") {
        Scrolling { ExtensionDataSourcePreferences(extensions, noEvents) }
    }

    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    @Test fun dataSourceEnglish() = render("extensions-data-source-en") {
        Scrolling { ExtensionDataSourcePreferences(extensions, noEvents) }
    }

    @Config(qualifiers = "de-rDE-w411dp-h2400dp-xhdpi")
    @Test fun dataSourceFetchSettings() = render("extensions-data-source-fetch") {
        Scrolling { ExtensionDataSourcePreferences(extensions.copy(productPolicy = extensions.productPolicy.copy(
            preferences = mapOf(activeKey to ExtensionPreferences.forTracks(setOf("DE_SUB", "DE_DUB")).copy(
                fetchMode = com.axiel7.anihyou.release.core.source.ExtensionFetchMode.STABLE,
                disabledRoles = setOf("RECENT", "CALENDAR"))))), noEvents) }
    }

    // ---- Matching

    private val matching = MatchingManagementState(
        loading = false,
        page = MappingPage(
            entries = listOf(
                ManagedMapping("m1", "r1", activeKey, "AniWorld", "Frieren", "frieren", "Staffel 2", 2, "Frieren: Beyond Journey's End Season 2", manual = true),
                ManagedMapping("m2", "r1", activeKey, "AniWorld", "Blue Box", "blue-box", "Staffel 2", 3, "Blue Box Season 2"),
                ManagedMapping("m3", "r1", activeKey, "AniWorld", "Kaiju No. 8", "kaiju-no-8", "Staffel 2", 1, "Kaiju No. 8 Season 2"),
            ),
            total = 128, sources = listOf(MappingSourceFacet(activeKey, "AniWorld", 128)), scopeTotal = 128,
        ),
        unmatched = listOf(
            UnmatchedSeries(activeKey, "psyren", 1, "PSYREN", UnmatchedSuggestion(9, "PSYREN", 0.82), "AniWorld"),
            UnmatchedSeries(activeKey, "tank-chair", 1, "TANK CHAIR", null, "AniWorld"),
        ),
        episodeRules = EpisodeRulesUpdateStatus(checkedAt = now.minusSeconds(3 * 86400).toEpochMilli()),
        lastMatched = 3,
    )

    private val noMatchingEvents = object : MatchingManagementEvent {
        override fun search(text: String) = Unit
        override fun filter(source: ExtensionSelectionKey?) = Unit
        override fun page(offset: Int) = Unit
        override fun select(entry: ManagedMapping, selected: Boolean) = Unit
        override fun clearSelection() = Unit
        override fun open(entry: ManagedMapping) = Unit
        override fun closeEditor() = Unit
        override fun targetQuery(text: String) = Unit
        override fun findTargets(next: Boolean) = Unit
        override fun choose(target: MappingTarget) = Unit
        override fun correct() = Unit
        override fun prepare(action: MappingAction, scope: MappingScope) = Unit
        override fun dismissConfirmation() = Unit
        override fun confirm() = Unit
        override fun cancel() = Unit
        override fun setOption(key: String, value: String) = Unit
        override fun askConfigurationReset() = Unit
        override fun dismissConfigurationReset() = Unit
        override fun resetConfiguration() = Unit
    }

    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    @Test fun matchingHubEnglish() = render("matching-hub-en") { MatchingManagementScreen(matching, noMatchingEvents) }

    @Test fun matchingHub() = render("matching-hub") { MatchingManagementScreen(matching, noMatchingEvents) }

    @Test fun matchingList() = render("matching-list") { MatchingManagementScreen(matching, noMatchingEvents, startOnList = true) }

    @Test fun matchingListDark() = render("matching-list-dark", dark = true) {
        MatchingManagementScreen(matching.copy(selected = mapOf("m2" to matching.page.entries[1])), noMatchingEvents, startOnList = true)
    }

    // ---- Streaming section

    private val navProvider = com.axiel7.anihyou.release.core.navigation.NavigationProvider(activeKey, "AniWorld", "a".repeat(64),
        setOf(com.axiel7.anihyou.release.core.extension.NavigationCapability.OVERVIEW_NAVIGATION,
            com.axiel7.anihyou.release.core.extension.NavigationCapability.EPISODE_NAVIGATION),
        setOf("aniworld.to"), setOf("DE_SUB"))
    private val navState = com.axiel7.anihyou.release.core.navigation.ProviderNavigationProductState(
        providers = listOf(navProvider), activeReleaseSource = activeKey,
        backlog = com.axiel7.anihyou.release.core.navigation.WatchBacklog(12, 3))

    @Composable private fun StreamingSection(pending: Boolean) {
        androidx.compose.material3.Text("Streaming-Webseiten", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(16.dp))
        com.axiel7.anihyou.feature.mediadetails.composables.ProviderOverviewField(
            navigationState = navState, onOpenProvider = {}, onChooseProvider = {},
            pendingProvider = if (pending) activeKey else null,
            streamingLinks = {
                androidx.compose.material3.AssistChip(onClick = {}, enabled = !pending,
                    label = { androidx.compose.material3.Text("Crunchyroll") },
                    modifier = Modifier.padding(horizontal = 4.dp))
            },
        )
        com.axiel7.anihyou.feature.mediadetails.composables.ProviderWatchNextFloatingActionButton(navState,
            loading = pending) {}
    }

    @Test fun streamingIdle() = render("streaming-idle") { StreamingSection(pending = false) }
    @Test fun streamingPending() = render("streaming-pending") { StreamingSection(pending = true) }
    @Test fun streamingPendingDark() = render("streaming-pending-dark", dark = true) { StreamingSection(pending = true) }

    private fun renderDialog(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            AniHyouTheme(darkTheme = dark, dynamicColor = false) {
                androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    content()
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onAllNodes(androidx.compose.ui.test.isDialog()).onFirst().captureToImage().asAndroidBitmap()
        val directory = File("build/ui-render").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun navigationErrorDialog() = renderDialog("navigation-error") {
        com.axiel7.anihyou.feature.mediadetails.composables.ProviderNavigationDialogs(
            error = com.axiel7.anihyou.release.core.navigation.NavigationUnavailableReason.NOT_IN_CATALOG,
            errorProviderName = "AniWorld", seriesChoice = null, onDismissError = {}, onChooseSeries = {}, onDismissSeriesChoice = {})
    }

    @Test fun navigationSeriesChoiceDialog() = renderDialog("navigation-series-choice") {
        com.axiel7.anihyou.feature.mediadetails.composables.ProviderNavigationDialogs(
            error = null, errorProviderName = null,
            seriesChoice = com.axiel7.anihyou.feature.mediadetails.ProviderSeriesChoice(
                com.axiel7.anihyou.feature.mediadetails.ProviderNavigationAction.Overview(activeKey), activeKey, "AniWorld",
                listOf(com.axiel7.anihyou.release.core.navigation.SeriesCandidate("monogatari", "Monogatari"),
                    com.axiel7.anihyou.release.core.navigation.SeriesCandidate("bakemonogatari", "Bakemonogatari"),
                    com.axiel7.anihyou.release.core.navigation.SeriesCandidate("nisemonogatari", "Nisemonogatari"))),
            onDismissError = {}, onChooseSeries = {}, onDismissSeriesChoice = {})
    }

    @Test fun navigationSeriesChoiceDark() = renderDialog("navigation-series-choice-dark", dark = true) {
        com.axiel7.anihyou.feature.mediadetails.composables.ProviderNavigationDialogs(
            error = null, errorProviderName = null,
            seriesChoice = com.axiel7.anihyou.feature.mediadetails.ProviderSeriesChoice(
                com.axiel7.anihyou.feature.mediadetails.ProviderNavigationAction.WatchNext, activeKey, "AniWorld",
                listOf(com.axiel7.anihyou.release.core.navigation.SeriesCandidate("frieren-beyond-journeys-end",
                    "Frieren: Beyond Journey's End"))),
            onDismissError = {}, onChooseSeries = {}, onDismissSeriesChoice = {})
    }

    @Test fun providerCatalogRefresh() = render("provider-catalog-refresh") {
        Scrolling {
            com.axiel7.anihyou.feature.settings.source.ProviderDisplayEditor(extensions.copy(canRefreshCatalog = true,
                catalogRefresh = mapOf(activeKey to com.axiel7.anihyou.release.core.navigation.CatalogRefreshResult.TOO_SOON)),
                noEvents)
        }
    }
}
