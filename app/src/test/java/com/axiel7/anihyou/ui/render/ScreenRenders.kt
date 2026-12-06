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
import com.axiel7.anihyou.core.ui.theme.AniHyouTheme
import com.axiel7.anihyou.feature.calendar.PostponementMediaMetadata
import com.axiel7.anihyou.feature.calendar.PostponementsUiState
import com.axiel7.anihyou.feature.calendar.PostponementsViewContent
import com.axiel7.anihyou.feature.settings.source.ExtensionDataSourcePreferences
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
            notice("Kaiju No. 8", 7, ObservationScheduleMarker.POSTPONED, 1, "Verschoben auf den 13.12.", seen = Duration.ofHours(5)),
            notice("Frieren", 12, ObservationScheduleMarker.RESCHEDULED, 2, "Neuer Termin: Freitag 18:00 Uhr"),
            notice("Dandadan", 3, ObservationScheduleMarker.CANCELLED, 3, "Fällt diese Woche aus", track = ObservationTrack.DE_DUB),
            notice("Ein Titel ohne Zuordnung", 5, ObservationScheduleMarker.POSTPONED, null, "Pausiert bis Januar"),
        ),
        history = listOf(
            notice("Solo Leveling", 9, ObservationScheduleMarker.POSTPONED, 4, "Verschoben um eine Woche",
                seen = Duration.ofDays(12), gone = Duration.ofDays(2)),
        ),
        observedAt = now.minusSeconds(7 * 60),
        metadata = mapOf(
            1 to PostponementMediaMetadata("Kaiju No. 8 Season 2", null, false),
            2 to PostponementMediaMetadata("Frieren: Beyond Journey's End", null, false),
            3 to PostponementMediaMetadata("Dandadan", null, false),
            4 to PostponementMediaMetadata("Solo Leveling Season 2", null, false),
        ),
        totalNotices = 4,
        markerCounts = mapOf(
            ObservationScheduleMarker.POSTPONED to 2,
            ObservationScheduleMarker.RESCHEDULED to 1,
            ObservationScheduleMarker.CANCELLED to 1,
        ),
    )

    @Test fun postponementsLight() = render("postponements-light") { PostponementsViewContent(postponements) }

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

    @Test fun manageExtensionsLight() = render("extensions-manage-light") {
        Scrolling { ExtensionSourcesSettingsSection(extensions, noEvents) }
    }

    @Test fun manageExtensionsDark() = render("extensions-manage-dark", dark = true) {
        Scrolling { ExtensionSourcesSettingsSection(extensions.copy(actionFailed = true), noEvents) }
    }

    @Test fun manageExtensionsEmpty() = render("extensions-manage-empty") {
        Scrolling { ExtensionSourcesSettingsSection(ExtensionSourcesUiState(), noEvents) }
    }

    @Test fun dataSourceLight() = render("extensions-data-source-light") {
        Scrolling { ExtensionDataSourcePreferences(extensions, noEvents) }
    }
}
