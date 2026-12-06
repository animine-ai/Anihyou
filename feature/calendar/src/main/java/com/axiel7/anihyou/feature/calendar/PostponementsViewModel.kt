package com.axiel7.anihyou.feature.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.axiel7.anihyou.core.base.PagedResult
import com.axiel7.anihyou.core.domain.repository.MediaRepository
import com.axiel7.anihyou.release.core.api.ExtensionPostponementNotice
import com.axiel7.anihyou.release.core.extension.ObservationScheduleMarker
import com.axiel7.anihyou.release.core.extension.ObservationTrack
import com.axiel7.anihyou.release.core.log.AppLog
import com.axiel7.anihyou.release.core.matching.SearchTitleFolding
import com.axiel7.anihyou.release.core.api.ExtensionPostponementPresentationRepository
import com.axiel7.anihyou.release.core.source.ExtensionProductPolicyRepository
import java.time.Instant
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import com.axiel7.anihyou.release.core.source.ExtensionSourceRepository
import com.axiel7.anihyou.release.core.source.usableExtension
import kotlinx.coroutines.launch

data class PostponementMediaMetadata(val title: String?, val cover: String?, val adult: Boolean)

data class PostponementsUiState(
    val notices: List<ExtensionPostponementNotice> = emptyList(),
    val observedAt: Instant? = null,
    val metadata: Map<Int, PostponementMediaMetadata> = emptyMap(),
    val isRefreshing: Boolean = false,
    val query: String = "",
    val totalNotices: Int = notices.size,
    /** Changes the source listed in the last 30 days and no longer lists, newest first. */
    val history: List<ExtensionPostponementNotice> = emptyList(),
    /** Only this kind of change is shown; null shows every kind. */
    val markerFilter: ObservationScheduleMarker? = null,
    /** How many current changes of each kind match the search, for the filter chips. */
    val markerCounts: Map<ObservationScheduleMarker, Int> = emptyMap(),
    /** The last pull-to-refresh ended without an answer of the source. */
    val refreshTimedOut: Boolean = false,
)

class PostponementsViewModel(
    presentationRepository: ExtensionPostponementPresentationRepository,
    productPolicyRepository: ExtensionProductPolicyRepository,
    private val mediaRepository: MediaRepository,
    sources: ExtensionSourceRepository,
    private val refreshScheduler: com.axiel7.anihyou.release.core.api.ExtensionReleaseRefreshScheduler? = null,
) : ViewModel() {
    private val refreshing = MutableStateFlow(false)
    private val timedOut = MutableStateFlow(false)
    private val query = MutableStateFlow("")
    private val markerFilter = MutableStateFlow<ObservationScheduleMarker?>(null)

    fun search(text: String) { query.value = text.take(128) }

    /** Shows only one kind of change; the same kind again shows every kind. */
    fun filter(marker: ObservationScheduleMarker?) {
        markerFilter.value = marker.takeIf { it != markerFilter.value }
    }
    private val metadata = MutableStateFlow<Map<Int, PostponementMediaMetadata>>(emptyMap())
    private val notices = combine(
        presentationRepository.presentation,
        productPolicyRepository.policy,
        sources.sources,
    ) { snapshot, policy, catalog ->
        val source = snapshot.source
        if (source != null && source == policy.activeReleaseSource &&
            catalog.usableExtension(source) != null
        ) {
            val tracks = policy.preferencesFor(source).enabledTracks
            val wanted = { notice: ExtensionPostponementNotice ->
                notice.track == ObservationTrack.UNKNOWN || notice.track.name in tracks
            }
            PostponementsUiState(
                // The newest change first; changes of the same listing keep the order of the source page.
                notices = snapshot.notices.filter(wanted).sortedByDescending { it.firstSeenAt ?: Instant.EPOCH },
                history = snapshot.history.filter(wanted).sortedByDescending { it.goneAt ?: Instant.EPOCH },
                observedAt = snapshot.observedAt,
            )
        } else {
            PostponementsUiState()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PostponementsUiState(),
    )

    private val view = combine(query, markerFilter, timedOut) { text, marker, timeout -> Triple(text, marker, timeout) }

    val uiState = combine(notices, metadata, refreshing, view) { state, details, busy, (text, marker, timeout) ->
        val matches = { notice: ExtensionPostponementNotice ->
            SearchTitleFolding.matches(text, notice.title, notice.mediaId?.let(details::get)?.title)
        }
        val found = state.notices.filter(matches)
        val counts = found.groupingBy { it.marker }.eachCount()
        // A filter for a kind that is gone (a refresh took its last change) does not hide everything.
        val effective = marker?.takeIf { it in counts }
        state.copy(
            notices = found.filter { effective == null || it.marker == effective },
            history = state.history.filter { matches(it) && (effective == null || it.marker == effective) },
            metadata = details, isRefreshing = busy, query = text, totalNotices = state.notices.size,
            markerFilter = effective, markerCounts = counts, refreshTimedOut = timeout && !busy,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PostponementsUiState())

    /** Pull to refresh: asks the active source for its postponement notices only, through the extension. */
    fun refresh() {
        if (refreshing.value) return
        AppLog.i("ui") { "user: refresh postponements (scheduler present=${refreshScheduler != null})" }
        refreshing.value = true
        timedOut.value = false
        refreshScheduler?.schedulePostponements()
        viewModelScope.launch {
            val before = notices.value.observedAt
            // The run is background work: the indicator ends with the new snapshot, or after a bounded wait.
            val answered = kotlinx.coroutines.withTimeoutOrNull(REFRESH_WAIT_MILLIS) {
                notices.first { it.observedAt != before }
            }
            timedOut.value = answered == null
            refreshing.value = false
        }
    }

    init {
        viewModelScope.launch {
            notices.map { state -> (state.notices + state.history).mapNotNull { it.mediaId }.toSet() }
                .distinctUntilChanged()
                .collectLatest { ids ->
                    // Existing AniList repository/cache supplies display metadata only.
                    // Mapping changes cancel obsolete requests; metadata cannot grant a binding.
                    // All entries in a few requests (50 per page) instead of one details request each.
                    ids.filterNot(metadata.value::containsKey).chunked(MEDIA_BY_IDS_PAGE).forEach { chunk ->
                        // One failed request (AniList rate limit while the matcher runs, no network) must not leave the
                        // entries without poster for good: the id set only changes with a new snapshot, so retry here.
                        var attempt = 0
                        while (true) {
                            val result = runCatching {
                                mediaRepository.getMediaByIdsPage(chunk, page = 1, perPage = MEDIA_BY_IDS_PAGE)
                                    .first { it !is PagedResult.Loading }
                            }.onFailure { error -> if (error is CancellationException) throw error }.getOrNull()
                            if (result is PagedResult.Success) {
                                metadata.value = metadata.value + result.list.associate { media ->
                                    media.id to PostponementMediaMetadata(
                                        title = media.basicMediaDetails.title?.userPreferred,
                                        cover = media.coverImage?.large,
                                        adult = media.basicMediaDetails.isAdult == true,
                                    )
                                }
                                val missing = chunk.filter { id -> result.list.none { it.id == id } }
                                if (missing.isNotEmpty()) AppLog.w("ui") { "AniList returned no media for $missing" }
                                break
                            }
                            attempt++
                            AppLog.w("ui") { "cover and title for ${chunk.size} postponed entries unavailable (attempt $attempt)" }
                            if (attempt >= COVER_RETRIES) break
                            kotlinx.coroutines.delay(COVER_RETRY_MILLIS * attempt)
                        }
                    }
                }
        }
    }
}

private const val COVER_RETRIES = 4
private const val COVER_RETRY_MILLIS = 5_000L
private const val REFRESH_WAIT_MILLIS = 30_000L
