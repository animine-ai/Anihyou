package com.axiel7.anihyou.release.core.api

import com.axiel7.anihyou.release.core.extension.ObservationScheduleMarker
import com.axiel7.anihyou.release.core.extension.ObservationTrack
import com.axiel7.anihyou.release.core.extension.ObservationInstallmentKind
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import java.time.Instant
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow

/**
 * Presentation-only postponement notice from the selected release extension.
 *
 * A notice does not grant release authority. [mediaId] is populated only when
 * the provider identity can be bound through an already active exact/high
 * external mapping; otherwise the raw provider title remains useful display
 * text but the UI must not invent a catalogue link.
 */
data class ExtensionPostponementNotice(
    val title: String,
    val sourceSeason: Int?,
    val navigationSeason: Int?,
    val installmentNumber: String?,
    val track: ObservationTrack,
    val marker: ObservationScheduleMarker,
    val rawText: String?,
    val providerSeriesKey: String?,
    val mediaId: Int?,
    val installmentKind: ObservationInstallmentKind = ObservationInstallmentKind.UNKNOWN,
    /** When the source first listed this change (kept across refreshes); null for a notice of an older cache. */
    val firstSeenAt: Instant? = null,
    /** When a completely read page no longer listed it: the change was taken back or is over. Null while it is listed. */
    val goneAt: Instant? = null,
) {
    /** Provider coordinates keep a correction on the same row; incomplete identities stay separate. */
    val presentationKey: String
        get() {
            val coordinates = listOf(
                providerSeriesKey.orEmpty(),
                if (installmentKind == ObservationInstallmentKind.FILM) "" else navigationSeason?.toString().orEmpty(),
                installmentNumber.orEmpty(), track.name, installmentKind.name,
            )
            val parts = if (providerSeriesKey != null &&
                (installmentKind == ObservationInstallmentKind.FILM || navigationSeason != null) &&
                installmentNumber != null && track != ObservationTrack.UNKNOWN &&
                installmentKind != ObservationInstallmentKind.UNKNOWN
            ) coordinates else coordinates + listOf(title, sourceSeason?.toString().orEmpty(), marker.name, rawText.orEmpty())
            return parts.joinToString("") { "${it.length}:$it" }
        }

    init {
        require(title.isNotBlank() && title.length <= 1024)
        require(sourceSeason == null || sourceSeason >= 0)
        require(navigationSeason == null || navigationSeason >= 0)
        require(installmentNumber == null || installmentNumber.length <= 32)
        require(rawText == null || rawText.length <= 2048)
        require(providerSeriesKey == null || providerSeriesKey.length in 1..128)
        require(mediaId == null || mediaId > 0)
        require(marker != ObservationScheduleMarker.NONE && marker != ObservationScheduleMarker.UNKNOWN)
    }
}

data class ExtensionPostponementSnapshot(
    val source: ExtensionSelectionKey? = null,
    val releaseGeneration: Long = 0,
    val packageDigest: String? = null,
    val packageGeneration: Long? = null,
    val observedAt: Instant? = null,
    val notices: List<ExtensionPostponementNotice> = emptyList(),
    /** Changes the source listed before and no longer lists, newest first, kept for a while so the past stays visible. */
    val history: List<ExtensionPostponementNotice> = emptyList(),
) {
    init {
        require(releaseGeneration >= 0)
        require(packageGeneration == null || packageGeneration >= 0)
        require(packageDigest == null || packageDigest.matches(Regex("[0-9a-f]{64}")))
        require(notices.size <= 512)
        require(history.size <= 512)
    }
}

interface ExtensionPostponementPresentationRepository {
    val snapshot: StateFlow<ExtensionPostponementSnapshot>
    /** Revalidates persisted bindings against current mappings before exposing catalogue links. */
    val presentation: Flow<ExtensionPostponementSnapshot> get() = snapshot
}
