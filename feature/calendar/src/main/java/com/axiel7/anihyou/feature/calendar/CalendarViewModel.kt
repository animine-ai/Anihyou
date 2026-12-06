package com.axiel7.anihyou.feature.calendar

import com.axiel7.anihyou.release.core.log.AppLog
import androidx.lifecycle.viewModelScope
import com.axiel7.anihyou.core.base.PagedResult
import com.axiel7.anihyou.core.common.utils.DateUtils.toTimestamp
import com.axiel7.anihyou.core.common.viewmodel.PagedUiStateViewModel
import com.axiel7.anihyou.release.core.api.EmptyReleasePresentationRepository
import com.axiel7.anihyou.release.core.api.ReleasePresentationRepository
import com.axiel7.anihyou.release.core.api.ReleaseUiCalendarItem
import com.axiel7.anihyou.core.domain.repository.DefaultPreferencesRepository
import com.axiel7.anihyou.core.domain.repository.ListPreferencesRepository
import com.axiel7.anihyou.core.domain.repository.MediaRepository
import com.axiel7.anihyou.core.model.CalendarStyle
import com.axiel7.anihyou.core.model.media.CalendarAiringEvent
import com.axiel7.anihyou.core.model.media.uniqueAiringEvents
import com.axiel7.anihyou.core.network.fragment.BasicMediaListEntry
import com.axiel7.anihyou.core.network.fragment.ExploreMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModel(
    private val mediaRepository: MediaRepository,
    private val defaultPreferencesRepository: DefaultPreferencesRepository,
    private val listPreferencesRepository: ListPreferencesRepository,
    private val releasePresentationRepository: ReleasePresentationRepository = EmptyReleasePresentationRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val extensionRefreshScheduler: com.axiel7.anihyou.release.core.api.ExtensionReleaseRefreshScheduler? = null,
) : PagedUiStateViewModel<CalendarUiState>(), CalendarEvent {

    /**
     * The calendar of the last visit in this process, if it is of today. A release calendar hardly changes within hours, so
     * it is shown at once, complete, and renewed in the background: nothing is built up row by row in front of the user.
     */
    private val cached: CalendarSessionCache.Snapshot? = CalendarSessionCache.snapshot
        ?.takeIf { it.state.today == nowLocalDateTime().toLocalDate() }

    override val initialState = cached?.state?.copy(
        selectedItem = null,
        error = null,
        isLoading = false,
        fetchFromNetwork = false,
        // The window is loaded; only scrolling past its end asks for more days.
        hasNextPage = false,
        autoScrollToToday = !CalendarFocusMemory.todayFocused,
    ) ?: CalendarUiState(
        day = nowLocalDateTime().minusDays(1),
        today = nowLocalDateTime().toLocalDate(),
        // Today is focused when the app is opened. A screen that comes back later in the same run keeps the user's position.
        autoScrollToToday = !CalendarFocusMemory.todayFocused,
        // The first window comes in one piece from [loadWindow], not day by day through the paging below.
        hasNextPage = false,
        contentReady = false,
    )

    private fun nowLocalDateTime(): LocalDateTime =
        LocalDateTime.ofInstant(clock.instant(), ZoneId.systemDefault())

    private val onMyList = defaultPreferencesRepository.calendarOnMyList
    private val myUserId = defaultPreferencesRepository.userId
    private val displayAdult = defaultPreferencesRepository.displayAdult

    /** The device-local date. It follows the clock: a screen that stays open across midnight must not keep yesterday. */
    private var today = nowLocalDateTime().toLocalDate()

    private val requestedMedia = HashSet<Int>()

    /**
     * A release source can name an entry that no loaded AniList day holds, as a dub does that runs weeks behind the
     * original. Cover and title of such an entry come from AniList by id, a few requests for all of them.
     */
    private fun loadMissingMedia(ids: Collection<Int>) {
        val state = mutableUiState.value
        val known = state.weeklyAnime.values.asSequence().flatten().map { it.media.id }.toSet()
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
                    AppLog.i("calendar") { "cover and title loaded by id: ${loaded.size} of ${chunk.size} entries" }
                    mutableUiState.update { it.copy(extraMedia = it.extraMedia + loaded).withTodayFirstItemIndex() }
                } else {
                    AppLog.w("calendar") { "cover and title by id unavailable for ${chunk.size} entries reason=${(result as? PagedResult.Error)?.message?.take(200)?.replace('\n', ' ') ?: "request failed"}, asked again with the next rows" }
                    requestedMedia -= chunk.toSet()
                }
            }
        }
    }

    override fun onMyListChanged(value: Boolean?) {
        AppLog.i("calendar") { "list filter=$value; source rows also require loaded AniList membership" }
        viewModelScope.launch {
            defaultPreferencesRepository.setCalendarOnMyList(value)
        }
    }

    override fun onShowAniListExtrasChanged(value: Boolean) {
        AppLog.i("calendar") { "AniList entries without a source match: $value" }
        viewModelScope.launch {
            defaultPreferencesRepository.setCalendarShowAniListExtras(value)
        }
    }

    override fun onChangeStyle(value: CalendarStyle) {
        viewModelScope.launch {
            listPreferencesRepository.setCalendarStyle(value)
        }
    }

    override fun onUpdateListEntry(viewListEntry: BasicMediaListEntry?) {
        mutableUiState.value.run {
            selectedItem?.let { selectedItem ->
                val updatedMedia = selectedItem.copy(
                    mediaListEntry = viewListEntry?.let {
                        ExploreMedia.MediaListEntry(
                            __typename = "ExploreMedia.MediaListEntry", id = viewListEntry.id,
                            mediaId = viewListEntry.mediaId, basicMediaListEntry = viewListEntry,
                        )
                    },
                )
                mutableUiState.update { state ->
                    state.copy(extraMedia = state.extraMedia + (selectedItem.id to updatedMedia),
                        weeklyAnime = state.weeklyAnime.mapValues { (_, events) ->
                        events.map { event ->
                            if (event.media.id == selectedItem.id) event.copy(media = updatedMedia) else event
                        }
                    }.toMutableMap()).withTodayFirstItemIndex()
                }
            }
        }
    }

    override fun selectItem(value: ExploreMedia?) {
        mutableUiState.update {
            it.copy(selectedItem = value)
        }
    }

    override fun onLoadMore() {
        if (uiState.value.isLoading) return
        if (uiState.value.hasNextPage) {
            mutableUiState.update { it.copy(page = it.page + 1, isLoading = true) }
        } else {
            nextDay()
        }
    }

    override fun nextDay() {
        AppLog.d("calendar") { "load next day after ${uiState.value.day.toLocalDate()}" }
        mutableUiState.update {
            it.copy(
                day = it.day.plusDays(1),
                page = 1,
                hasNextPage = true,
                isLoading = true,
            )
        }
    }

    override fun refresh() {
        AppLog.i("calendar") { "pull to refresh: AniList window renewed in place, extension refresh scheduled=${extensionRefreshScheduler != null}" }
        extensionRefreshScheduler?.scheduleNow()
        // What is shown stays until the new window is complete; then it is exchanged in one step.
        mutableUiState.update { it.copy(fetchFromNetwork = true, isLoading = true, autoScrollToToday = false) }
        loadWindow(network = true, userRefresh = true)
    }

    private var windowJob: Job? = null

    /** Whether the rows of the release source have arrived once; the first window waits a moment for them. */
    private val releaseRowsArrived = MutableStateFlow(false)

    /**
     * The days from yesterday to the last loaded day, in one range request (pages of 50, one after another) instead of one
     * request per day, together with the covers of source entries that no AniList day holds. The result replaces those days
     * in a single state change, so the list does not grow and reorder in front of the user. A failure keeps what is shown.
     */
    private fun loadWindow(network: Boolean, userRefresh: Boolean = false) {
        windowJob?.cancel()
        windowJob = viewModelScope.launch {
            val started = System.nanoTime()
            val from = today.minusDays(1)
            val to = maxOf(mutableUiState.value.day.toLocalDate(), today)
            val listFilter = onMyList.first()
            val adult = displayAdult.first() == true
            val events = fetchRange(from, to, listFilter, adult, network)
            if (events == null) {
                mutableUiState.update {
                    it.copy(isLoading = false, fetchFromNetwork = false, contentReady = true,
                        error = if (userRefresh || !it.contentReady) it.error ?: WINDOW_FAILED else it.error)
                }
                return@launch
            }
            // The rows of the source decide which AniList entries show; they come from the database and are normally
            // there already. The first window waits briefly for them, so rows are not replaced right after they appear.
            if (!mutableUiState.value.contentReady) {
                withTimeoutOrNull(RELEASE_ROWS_WAIT_MILLIS) { releaseRowsArrived.first { it } }
            }
            val known = events.asSequence().map { it.media.id }.toSet()
            val extra = fetchMissingMedia(mutableUiState.value.releaseCalendarRows.mapNotNull { it.mediaId }, known)
            mutableUiState.update { state ->
                val kept = state.weeklyAnime.filterKeys { it < from || it > to }.values.flatten()
                val updatedMap = (kept + events).uniqueAiringEvents()
                    .groupBy { it.localDate(ZoneId.systemDefault()) }
                    .toMutableMap()
                val knownIds = updatedMap.values.asSequence().flatten().map { it.media.id }.toSet()
                state.copy(
                    weeklyAnime = updatedMap,
                    extraMedia = state.extraMedia + extra,
                    providerOnlyByDate = state.releaseCalendarRows.providerOnlyByDate(
                        knownMediaIds = knownIds, fallbackDate = state.day.toLocalDate(),
                    ),
                    day = to.atStartOfDay(),
                    page = 1,
                    hasNextPage = false,
                    isLoading = false,
                    fetchFromNetwork = false,
                    contentReady = true,
                    error = null,
                ).withTodayFirstItemIndex()
            }
            AppLog.i("calendar") {
                "window $from..$to network=$network events=${events.size} extraCovers=${extra.size} " +
                    "in ${(System.nanoTime() - started) / 1_000_000} ms"
            }
        }
    }

    /** Every airing between the two days, page after page; null if a page fails (what is shown then stays). */
    private suspend fun fetchRange(
        from: LocalDate, to: LocalDate, listFilter: Boolean?, adult: Boolean, network: Boolean,
    ): List<CalendarAiringEvent>? {
        val start = from.atStartOfDay().toTimestamp(isEndOfDay = false)
        val end = to.atStartOfDay().toTimestamp(isEndOfDay = true)
        val events = ArrayList<CalendarAiringEvent>()
        var page = 1
        while (page <= MAX_WINDOW_PAGES) {
            val result = runCatching {
                mediaRepository.getCalendarAiringEventsPage(
                    airingAtGreater = start, airingAtLesser = end, onMyList = listFilter, isAdult = adult,
                    page = page, perPage = 50, fetchFromNetwork = network,
                ).first { it !is PagedResult.Loading }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            when (result) {
                is PagedResult.Success -> {
                    events += result.list
                    if (!result.hasNextPage) return events
                    page++
                }
                is PagedResult.Error -> {
                    AppLog.w("calendar") { "window page $page failed: ${result.message.take(200).replace('\n', ' ')}" }
                    return null
                }
                else -> return null
            }
        }
        return events
    }

    /** Cover and title of source entries no AniList day holds, in requests of 50; a failure only leaves them out for now. */
    private suspend fun fetchMissingMedia(ids: Collection<Int>, known: Set<Int>): Map<Int, ExploreMedia> {
        val state = mutableUiState.value
        val missing = ids.filter { it > 0 && it !in known && it !in state.extraMedia && it !in requestedMedia }.distinct()
        if (missing.isEmpty()) return emptyMap()
        val loaded = HashMap<Int, ExploreMedia>()
        missing.chunked(MEDIA_BY_IDS_PAGE).forEach { chunk ->
            val result = withTimeoutOrNull(MISSING_MEDIA_WAIT_MILLIS) {
                runCatching {
                    mediaRepository.getMediaByIdsPage(chunk, page = 1, perPage = MEDIA_BY_IDS_PAGE)
                        .first { it !is PagedResult.Loading }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            }
            if (result is PagedResult.Success) {
                requestedMedia += chunk
                result.list.forEach { loaded[it.id] = it }
            }
        }
        return loaded
    }

    override fun refreshDay(date: LocalDate) {
        val start = date.atStartOfDay().toTimestamp(isEndOfDay = false)
        val end = date.atStartOfDay().toTimestamp(isEndOfDay = true)
        viewModelScope.launch {
            val animes = mutableListOf<CalendarAiringEvent>()
            var currentPage = 1
            var hasNextPage = true
            var fetchFailed = false

            mutableUiState.update {
                it.copy(isLoading = true)
            }

            while (hasNextPage) {
                var pageEvents = emptyList<CalendarAiringEvent>()
                mediaRepository.getCalendarAiringEventsPage(
                    airingAtGreater = start,
                    airingAtLesser = end,
                    onMyList = mutableUiState.value.onMyList,
                    isAdult = displayAdult.first() == true,
                    page = currentPage,
                    perPage = 50,
                    fetchFromNetwork = true,
                ).collect { result ->
                    if (result is PagedResult.Success) {
                        pageEvents = result.list
                        hasNextPage = result.hasNextPage
                    } else if (result is PagedResult.Error) {
                        fetchFailed = true
                        hasNextPage = false
                        mutableUiState.update {
                            result.toUiState(loadingWhen = it.page == 1)
                        }
                    }
                }
                if (fetchFailed) return@launch
                animes.addAll(pageEvents)
                currentPage++
            }

            mutableUiState.update { state ->
                val updatedMap = state.weeklyAnime.withAiringPage(date, replaceDay = true, animes)
                state.copy(
                    weeklyAnime = updatedMap,
                    providerOnlyByDate = state.releaseCalendarRows.providerOnlyByDate(
                        knownMediaIds = updatedMap.values
                            .asSequence()
                            .flatten()
                            .map { it.media.id }
                            .toSet(),
                        fallbackDate = state.day.toLocalDate(),
                    ),
                    isLoading = false,
                ).withTodayFirstItemIndex()
            }
        }
    }

    override fun onScreenEntered() {
        val focusToday = !CalendarFocusMemory.todayFocused
        AppLog.i("calendar") {
            "screen entered: ${if (focusToday) "first visit of this run, focus today" else "keep the position"} " +
                "(anchor ready=${uiState.value.todayAnchorReady}, index=${uiState.value.todayFirstItemIndex})"
        }
        mutableUiState.update { if (focusToday) it.copy(autoScrollToToday = true) else it.copy(autoScrollToToday = false) }
    }

    override fun onAutoScrolled() {
        // Initial focus is one-shot; the Today index remains available for the FAB.
        mutableUiState.update { it.copy(autoScrollToToday = false) }
    }

    init {
        // Midnight: re-anchor Today and the request window, without moving what the user is looking at.
        viewModelScope.launch {
            while (true) {
                delay(millisUntilNextLocalDay(ZonedDateTime.ofInstant(clock.instant(), ZoneId.systemDefault())))
                val date = nowLocalDateTime().toLocalDate()
                if (date != today) {
                    today = date
                    mutableUiState.update { it.copy(today = date, autoScrollToToday = false).withTodayFirstItemIndex() }
                }
            }
        }
        mutableUiState
            .map { state ->
                maxOf(today.plusDays(14), state.day.toLocalDate().plusDays(14))
            }
            .distinctUntilChanged()
            .flatMapLatest { endDate ->
                myUserId.flatMapLatest { accountId ->
                    releasePresentationRepository.observeCalendar(
                        accountId = accountId?.toLong(),
                        range = today.minusDays(14)..endDate,
                    )
                }
            }
            .onEach { rows ->
                releaseRowsArrived.value = true
                mutableUiState.update { state ->
                    val authoritativeRows = rows.filter { it.isAuthoritative }
                    AppLog.i("calendar") {
                        "extension rows received=${rows.size} authoritative=${authoritativeRows.size} " +
                            "days=${authoritativeRows.mapNotNull { it.sourceDate }.distinct().size} -> source is main: ${authoritativeRows.isNotEmpty()}"
                    }
                    val byMedia = authoritativeRows
                        .mapNotNull { it.mediaId }
                        .distinct()
                        .associateWith { mediaId ->
                            authoritativeRows
                                .filter { it.mediaId == mediaId }
                                .sortedForPresentation()
                        }
                    state.copy(
                        releaseCalendarRows = rows,
                        providerRowsByDate = authoritativeRows.providerRowsByDate(
                            fallbackDate = state.day.toLocalDate(),
                        ),
                        releaseByMediaId = byMedia,
                        providerOnlyByDate = rows.providerOnlyByDate(
                            knownMediaIds = state.weeklyAnime.values
                                .asSequence()
                                .flatten()
                                .map { it.media.id }
                                .toSet(),
                            fallbackDate = state.day.toLocalDate(),
                        ),
                    ).withTodayFirstItemIndex()
                }
                // Before the first window is there, the window itself fetches these covers together with the days.
                if (mutableUiState.value.contentReady) loadMissingMedia(rows.mapNotNull { it.mediaId })
            }
            .launchIn(viewModelScope)

        defaultPreferencesRepository.calendarShowAniListExtras
            .onEach { value -> mutableUiState.update { it.copy(showAniListExtras = value == true) } }
            .launchIn(viewModelScope)

        defaultPreferencesRepository.calendarCombineTracks
            .onEach { value -> mutableUiState.update { it.copy(combineSimultaneousTracks = value == true).withTodayFirstItemIndex() } }
            .launchIn(viewModelScope)

        var firstListFilter = true
        onMyList.onEach { onMyListVal ->
            val first = firstListFilter
            firstListFilter = false
            val current = mutableUiState.value
            val sameFilter = current.onMyList == onMyListVal
            when {
                first && current.contentReady && sameFilter -> {
                    // The calendar of the last visit is shown; it is renewed quietly once it is older than a few minutes.
                    val age = cached?.let { Duration.between(it.savedAt, clock.instant()) }
                    if (age == null || age > REVALIDATE_AFTER) loadWindow(network = true)
                }
                first && !current.contentReady -> {
                    mutableUiState.update { it.copy(onMyList = onMyListVal, isLoading = true) }
                    loadWindow(network = false)
                }
                sameFilter -> Unit
                else -> {
                    AppLog.i("calendar") { "list filter $onMyListVal: the window is loaded again" }
                    mutableUiState.update {
                        it.copy(
                            onMyList = onMyListVal,
                            // Keep membership/cover metadata when the AniList days are loaded again.
                            extraMedia = it.extraMedia + it.weeklyAnime.values.asSequence().flatten()
                                .map { event -> event.media }.associateBy { media -> media.id },
                            weeklyAnime = mutableMapOf(),
                            day = nowLocalDateTime().minusDays(1),
                            todayFirstItemIndex = 0,
                            todayAnchorReady = false,
                            autoScrollToToday = true,
                            page = 1,
                            hasNextPage = false,
                            isLoading = true,
                            contentReady = false,
                        )
                    }
                    loadWindow(network = false)
                }
            }
        }.launchIn(viewModelScope)

        // Whatever the calendar holds is kept for the next visit in this process.
        mutableUiState
            .filter { it.contentReady && !it.isLoading }
            .onEach { CalendarSessionCache.snapshot = CalendarSessionCache.Snapshot(it, clock.instant()) }
            .launchIn(viewModelScope)

        mutableUiState
            .filter { it.hasNextPage }
            .combine(displayAdult, ::Pair)
            .distinctUntilChanged { (oldState, oldAdult), (newState, newAdult) ->
                oldState.page == newState.page &&
                        oldState.day == newState.day &&
                        oldState.onMyList == newState.onMyList &&
                        oldAdult == newAdult
            }
            .flatMapLatest { (uiState, displayAdult) ->
                val start = uiState.day.toTimestamp(isEndOfDay = false)
                val end = uiState.day.toTimestamp(isEndOfDay = true)
                mediaRepository.getCalendarAiringEventsPage(
                    airingAtGreater = start,
                    airingAtLesser = end,
                    onMyList = onMyList.first(),
                    isAdult = displayAdult == true,
                    page = uiState.page,
                    perPage = 50,
                    fetchFromNetwork = uiState.fetchFromNetwork,
                ).map { result -> Triple(uiState.day.toLocalDate(), uiState.page, result) }
            }
            .onEach { (requestedDate, requestedPage, result) ->
                if (result is PagedResult.Success) {
                    mutableUiState.updateAndGet { state ->
                        val updatedMap = state.weeklyAnime.withAiringPage(
                            requestedDate, replaceDay = requestedPage == 1, events = result.list,
                        )

                        AppLog.i("calendar") {
                            "AniList page day=$requestedDate page=$requestedPage got=${result.list.size} hasNext=${result.hasNextPage} " +
                                "replaceDay=${requestedPage == 1} days=${updatedMap.size} events=${updatedMap.values.sumOf { it.size }}"
                        }
                        state.copy(
                            weeklyAnime = updatedMap,
                            providerOnlyByDate = state.releaseCalendarRows.providerOnlyByDate(
                                knownMediaIds = updatedMap.values
                                    .asSequence()
                                    .flatten()
                                    .map { it.media.id }
                                    .toSet(),
                                fallbackDate = state.day.toLocalDate(),
                            ),
                            hasNextPage = result.hasNextPage,
                            isLoading = false,
                        ).withTodayFirstItemIndex()
                    }.also {
                        if (it.day.toLocalDate() < today) onLoadMore()
                    }
                } else if (result is PagedResult.Loading) {
                    if (mutableUiState.value.page == 1) {
                        mutableUiState.update { it.copy(isLoading = true) }
                    }
                } else if (result is PagedResult.Error) {
                    AppLog.w("calendar") { "AniList page day=$requestedDate page=$requestedPage failed: ${result.message}" }
                    mutableUiState.update {
                        it.copy(
                            error = result.message,
                            isLoading = false,
                            hasNextPage = !result.message.contains("Too many requests"),
                        )
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    private fun CalendarUiState.withTodayFirstItemIndex(): CalendarUiState {
        val days = presentationDays()
        val index = days.filter { it.date < today }
            .sumOf { it.rows.size + 1 } // exactly the displayed rows plus their date header
        // The list starts at yesterday. Today is only a stable anchor once the days before it have arrived, otherwise the
        // one-shot initial focus is spent on an index that still moves and the screen stays at the top.
        val ready = contentReady && isTodayAnchorStable(day.toLocalDate(), today, hasNextPage, error)
        AppLog.d("calendar") {
            "today anchor index=$index ready=$ready loadedDay=${day.toLocalDate()} today=$today hasNext=$hasNextPage " +
                "autoFocus=$autoScrollToToday days=${days.size}"
        }
        return copy(
            todayFirstItemIndex = index,
            todayAnchorReady = ready,
        )
    }
}

/** The wait until the device-local date changes, DST days included (a local day is 23 to 25 hours long). */
internal fun millisUntilNextLocalDay(now: ZonedDateTime): Long =
    Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.zone)).toMillis()
        .coerceAtLeast(1_000L) + 500L

/** The loaded request window has reached today, or nothing more will load (end of data, error). */
internal fun isTodayAnchorStable(loadedDay: LocalDate, today: LocalDate, hasNextPage: Boolean, error: String?): Boolean =
    loadedDay >= today || !hasNextPage || error != null

/** How many entries one request for cover and title by id asks for (AniList allows 50 per page). */
internal const val MEDIA_BY_IDS_PAGE = 50

/** A window of a few days holds a few hundred airings; this bounds a misbehaving pager. */
private const val MAX_WINDOW_PAGES = 20

/** How long the first window waits for the rows of the release source (they come from the local database). */
private const val RELEASE_ROWS_WAIT_MILLIS = 1_500L

/** How long the first window waits for the covers of source-only entries before it shows without them. */
private const val MISSING_MEDIA_WAIT_MILLIS = 2_500L

/** A calendar of the last visit older than this is renewed in the background when the screen comes back. */
private val REVALIDATE_AFTER: Duration = Duration.ofMinutes(10)

private const val WINDOW_FAILED = "The calendar could not be loaded"

/** What the list calendar showed last in this process, see [CalendarViewModel.initialState]. */
internal object CalendarSessionCache {
    data class Snapshot(val state: CalendarUiState, val savedAt: java.time.Instant)

    @Volatile var snapshot: Snapshot? = null
}
