package com.axiel7.anihyou.feature.calendar.week

import androidx.lifecycle.viewModelScope
import com.axiel7.anihyou.core.base.PagedResult
import com.axiel7.anihyou.core.common.utils.DateUtils.toTimestamp
import com.axiel7.anihyou.core.common.viewmodel.UiStateViewModel
import com.axiel7.anihyou.core.domain.repository.DefaultPreferencesRepository
import com.axiel7.anihyou.core.domain.repository.MediaRepository
import com.axiel7.anihyou.core.model.media.CalendarAiringEvent
import com.axiel7.anihyou.core.model.media.uniqueAiringEvents
import com.axiel7.anihyou.core.network.fragment.BasicMediaListEntry
import com.axiel7.anihyou.core.network.fragment.ExploreMedia
import com.axiel7.anihyou.feature.calendar.CalendarFocusMemory
import com.axiel7.anihyou.feature.calendar.MEDIA_BY_IDS_PAGE
import com.axiel7.anihyou.release.core.api.EmptyReleasePresentationRepository
import com.axiel7.anihyou.release.core.api.ExtensionReleaseRefreshScheduler
import com.axiel7.anihyou.release.core.api.ReleasePresentationRepository
import com.axiel7.anihyou.release.core.log.AppLog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** More pages than this for one week are not expected (50 per page); the guard keeps a misbehaving API from looping. */
private const val MAX_PAGES_PER_WEEK = 30

/** A week of an earlier visit older than this is renewed in the background when it is shown again. */
private val WEEK_REVALIDATE_AFTER: java.time.Duration = java.time.Duration.ofMinutes(10)

/**
 * The weeks the week calendar loaded in this process. A release calendar hardly changes within hours: a week that comes
 * back is shown at once, complete, and renewed in the background when it is older than [WEEK_REVALIDATE_AFTER].
 */
internal object CalendarWeekSessionCache {
    data class Entry(
        val onMyList: Boolean?,
        val airingEvents: Map<LocalDate, List<CalendarAiringEvent>>,
        val extraMedia: Map<Int, ExploreMedia>,
        val savedAt: java.time.Instant,
    )

    private val weeks = java.util.concurrent.ConcurrentHashMap<LocalDate, Entry>()

    fun get(weekStart: LocalDate, onMyList: Boolean?): Entry? = weeks[weekStart]?.takeIf { it.onMyList == onMyList }

    /** The list filter the last week was loaded with; the restored state starts with it, so it is not loaded twice. */
    @Volatile var lastFilter: Boolean? = null

    fun put(weekStart: LocalDate, entry: Entry) {
        weeks[weekStart] = entry
        // A handful of weeks is all a visit pages through; older ones go.
        if (weeks.size > 6) weeks.keys.sorted().take(weeks.size - 6).forEach(weeks::remove)
    }
}

/**
 * The week calendar. Besides the AniList airing events of the days it reads the rows of the active release source, as the
 * list calendar does, so a day shows the same entries, times and SUB/DUB tracks as the same day in the list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CalendarWeekViewModel(
    private val mediaRepository: MediaRepository,
    private val defaultPreferencesRepository: DefaultPreferencesRepository,
    private val releasePresentationRepository: ReleasePresentationRepository = EmptyReleasePresentationRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val extensionRefreshScheduler: ExtensionReleaseRefreshScheduler? = null,
) : UiStateViewModel<CalendarWeekUiState>(), CalendarWeekEvent {

    private fun localToday(): LocalDate = clock.instant().atZone(ZoneId.systemDefault()).toLocalDate()

    override val initialState = localToday().let { today ->
        // The day the user looked at stays across a visit elsewhere in the same run; a new run starts on today.
        val selected = CalendarFocusMemory.weekSelected ?: today
        val weekStart = weekStartOf(selected)
        val base = CalendarWeekUiState(weekStart = weekStart, selectedDate = selected, today = today)
        val lastFilter = CalendarWeekSessionCache.lastFilter
        CalendarWeekSessionCache.get(weekStart, lastFilter)?.let { cached ->
            base.copy(
                onMyList = lastFilter,
                airingEvents = cached.airingEvents,
                loadedDays = base.days.toSet(),
                extraMedia = cached.extraMedia,
                isLoading = false,
            )
        } ?: base
    }

    private val displayAdult = defaultPreferencesRepository.displayAdult
    private val myUserId = defaultPreferencesRepository.userId

    private val requestedMedia = HashSet<Int>()
    private var loadJob: Job? = null

    override fun selectDay(date: LocalDate) {
        CalendarFocusMemory.weekSelected = date.takeIf { it != localToday() }
        mutableUiState.update { it.copy(selectedDate = date, today = localToday()) }
    }

    override fun previousWeek() = showWeekOf(mutableUiState.value.weekStart.minusWeeks(1))

    override fun nextWeek() = showWeekOf(mutableUiState.value.weekStart.plusWeeks(1))

    /** The same weekday in another week stays selected, as the strip would show it. */
    private fun showWeekOf(weekStart: LocalDate) {
        CalendarFocusMemory.weekSelected = weekStart.plusDays(mutableUiState.value.selectedDate.dayOfWeek.value - 1L)
            .takeIf { it != localToday() }
        val cached = CalendarWeekSessionCache.get(weekStart, mutableUiState.value.onMyList)
        mutableUiState.update {
            it.copy(
                weekStart = weekStart,
                selectedDate = weekStart.plusDays(it.selectedDate.dayOfWeek.value - 1L),
                today = localToday(),
                airingEvents = if (cached != null) it.airingEvents + cached.airingEvents else it.airingEvents,
                extraMedia = if (cached != null) cached.extraMedia + it.extraMedia else it.extraMedia,
                loadedDays = if (cached != null) (0L..6L).map { day -> weekStart.plusDays(day) }.toSet() else emptySet(),
                fetchFromNetwork = false,
            )
        }
        if (cached == null) loadWeek() else revalidateIfStale(cached)
    }

    private fun revalidateIfStale(cached: CalendarWeekSessionCache.Entry) {
        if (java.time.Duration.between(cached.savedAt, clock.instant()) > WEEK_REVALIDATE_AFTER) loadWeek(network = true)
        else loadMissingMediaOfWeek()
    }

    override fun goToToday() {
        val today = localToday()
        val reload = weekStartOf(today) != mutableUiState.value.weekStart
        CalendarFocusMemory.weekSelected = null
        mutableUiState.update { it.copy(weekStart = weekStartOf(today), selectedDate = today, today = today) }
        if (reload) {
            val cached = CalendarWeekSessionCache.get(weekStartOf(today), mutableUiState.value.onMyList)
            if (cached != null) {
                mutableUiState.update {
                    it.copy(airingEvents = it.airingEvents + cached.airingEvents, extraMedia = cached.extraMedia + it.extraMedia,
                        loadedDays = it.days.toSet(), fetchFromNetwork = false)
                }
                revalidateIfStale(cached)
            } else {
                mutableUiState.update { it.copy(loadedDays = emptySet(), fetchFromNetwork = false) }
                loadWeek()
            }
        }
    }

    override fun refresh() {
        AppLog.i("calendar") { "week refresh: ${uiState.value.weekStart} asked again, extension refresh scheduled=${extensionRefreshScheduler != null}" }
        extensionRefreshScheduler?.scheduleNow()
        // The week stays on screen and is exchanged in one step when the new one is complete.
        mutableUiState.update { it.copy(fetchFromNetwork = true, today = localToday()) }
        loadWeek(network = true)
    }

    override fun onUpdateListEntry(newListEntry: BasicMediaListEntry?) {
        val selected = mutableUiState.value.selectedItem ?: return
        val updated = selected.copy(
            mediaListEntry = newListEntry?.let {
                ExploreMedia.MediaListEntry(
                    __typename = "ExploreMedia.MediaListEntry",
                    id = newListEntry.id,
                    mediaId = newListEntry.mediaId,
                    basicMediaListEntry = newListEntry,
                )
            },
        )
        mutableUiState.update { state ->
            state.copy(
                extraMedia = state.extraMedia + (selected.id to updated),
                airingEvents = state.airingEvents.mapValues { (_, events) ->
                    events.map { event -> if (event.media.id == selected.id) event.copy(media = updated) else event }
                },
            )
        }
    }

    override fun selectItem(value: ExploreMedia?) {
        mutableUiState.update { it.copy(selectedItem = value) }
    }

    /**
     * The shown week in one range request (pages of 50) instead of one request per day. The days are exchanged in a single
     * state change when the week is complete, so the strip and the list never fill up one day at a time; a failure keeps
     * what is shown and names the error.
     */
    private fun loadWeek(network: Boolean = mutableUiState.value.fetchFromNetwork) {
        loadJob?.cancel()
        val state = mutableUiState.value
        val weekStart = state.weekStart
        val days = state.days
        val listFilter = state.onMyList
        mutableUiState.update { it.copy(isLoading = true) }
        loadJob = viewModelScope.launch {
            val started = System.nanoTime()
            val adult = displayAdult.first() == true
            val start = weekStart.atStartOfDay().toTimestamp(isEndOfDay = false)
            val end = weekStart.plusDays(6).atStartOfDay().toTimestamp(isEndOfDay = true)
            val collected = ArrayList<CalendarAiringEvent>()
            var page = 1
            while (page <= MAX_PAGES_PER_WEEK) {
                val result = mediaRepository.getCalendarAiringEventsPage(
                    airingAtGreater = start,
                    airingAtLesser = end,
                    onMyList = listFilter,
                    isAdult = adult,
                    page = page,
                    perPage = 50,
                    fetchFromNetwork = network,
                ).first { it !is PagedResult.Loading }
                when (result) {
                    is PagedResult.Success -> {
                        collected += result.list
                        if (!result.hasNextPage) break
                        page += 1
                    }
                    is PagedResult.Error -> {
                        AppLog.w("calendar") { "week $weekStart page $page failed: ${result.message}" }
                        mutableUiState.update { it.copy(error = result.message, isLoading = false, fetchFromNetwork = false) }
                        return@launch
                    }
                    PagedResult.Loading -> return@launch
                }
            }
            val zone = ZoneId.systemDefault()
            val byDay = collected.uniqueAiringEvents().groupBy { it.localDate(zone) }
            val week = days.associateWith { byDay[it].orEmpty() }
            mutableUiState.update {
                it.copy(
                    airingEvents = it.airingEvents.filterKeys { date -> date !in week } + week,
                    loadedDays = it.loadedDays + days,
                    isLoading = false,
                    fetchFromNetwork = false,
                )
            }
            AppLog.i("calendar") {
                "week $weekStart loaded: ${collected.size} airings in $page page(s), ${(System.nanoTime() - started) / 1_000_000} ms"
            }
            CalendarWeekSessionCache.lastFilter = listFilter
            CalendarWeekSessionCache.put(weekStart, CalendarWeekSessionCache.Entry(
                listFilter, week, mutableUiState.value.extraMedia, clock.instant(),
            ))
            loadMissingMediaOfWeek()
        }
    }

    private fun loadMissingMediaOfWeek() {
        val state = mutableUiState.value
        val week = state.days.toSet()
        loadMissingMedia(
            state.releaseRows.filter { (it.sourceDate ?: state.today) in week }.mapNotNull { it.mediaId },
        )
    }

    /**
     * A source can name an entry that no loaded AniList day holds, as a dub does that runs weeks behind the original.
     * Cover and title of such an entry come from AniList by id; nothing is guessed when AniList does not answer.
     */
    private fun loadMissingMedia(ids: Collection<Int>) {
        val state = mutableUiState.value
        val known = state.airingEvents.values.asSequence().flatten().mapTo(HashSet()) { it.media.id }
        val missing = ids.filter { it > 0 && it !in known && it !in state.extraMedia && it !in requestedMedia }.distinct()
        if (missing.isEmpty()) return
        requestedMedia += missing
        viewModelScope.launch {
            missing.chunked(MEDIA_BY_IDS_PAGE).forEach { chunk ->
                val result = runCatching {
                    mediaRepository.getMediaByIdsPage(chunk, page = 1, perPage = MEDIA_BY_IDS_PAGE)
                        .first { it !is PagedResult.Loading }
                }.getOrNull()
                if (result is PagedResult.Success) {
                    val loaded = result.list.associateBy { it.id }
                    AppLog.i("calendar") { "week cover and title loaded by id: ${loaded.size} of ${chunk.size} entries" }
                    mutableUiState.update { it.copy(extraMedia = it.extraMedia + loaded) }
                } else {
                    AppLog.w("calendar") { "week cover and title by id unavailable for ${chunk.size} entries, asked again with the next rows" }
                    requestedMedia -= chunk.toSet()
                }
            }
        }
    }

    init {
        // The rows of the active source around today and around the shown week: whether a source is the main calendar
        // means the same here as in the list and in the tabs.
        myUserId
            .flatMapLatest { accountId ->
                mutableUiState
                    .map { it.weekStart }
                    .distinctUntilChanged()
                    .flatMapLatest { weekStart ->
                        val today = localToday()
                        releasePresentationRepository.observeCalendar(
                            accountId = accountId?.toLong(),
                            range = minOf(today.minusDays(14), weekStart)..maxOf(today.plusDays(14), weekStart.plusDays(6)),
                        )
                    }
            }
            .onEach { rows ->
                mutableUiState.update { it.copy(releaseRows = rows) }
                loadMissingMediaOfWeek()
            }
            .launchIn(viewModelScope)

        defaultPreferencesRepository.calendarShowAniListExtras
            .onEach { value -> mutableUiState.update { it.copy(showAniListExtras = value == true) } }
            .launchIn(viewModelScope)

        defaultPreferencesRepository.calendarCombineTracks
            .onEach { value -> mutableUiState.update { it.copy(combineSimultaneousTracks = value == true) } }
            .launchIn(viewModelScope)

        // The list filter changes what AniList is asked for. Its first value decides whether the week kept from an earlier
        // visit can stay (it is renewed in the background when it is old) or the week is loaded now.
        var firstFilter = true
        defaultPreferencesRepository.calendarOnMyList
            .distinctUntilChanged()
            .onEach { value ->
                val first = firstFilter
                firstFilter = false
                val state = mutableUiState.value
                val cached = CalendarWeekSessionCache.get(state.weekStart, value)
                when {
                    first && value == state.onMyList && cached != null && state.loadedDays.containsAll(state.days) ->
                        revalidateIfStale(cached)
                    value != state.onMyList || first -> {
                        mutableUiState.update { it.copy(onMyList = value, loadedDays = emptySet()) }
                        loadWeek()
                    }
                }
            }
            .launchIn(viewModelScope)
    }
}
