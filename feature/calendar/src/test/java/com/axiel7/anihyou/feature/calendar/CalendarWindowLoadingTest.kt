package com.axiel7.anihyou.feature.calendar

import androidx.lifecycle.viewModelScope
import com.axiel7.anihyou.core.base.PagedResult
import com.axiel7.anihyou.core.domain.repository.DefaultPreferencesRepository
import com.axiel7.anihyou.core.domain.repository.ListPreferencesRepository
import com.axiel7.anihyou.core.domain.repository.MediaRepository
import com.axiel7.anihyou.core.model.media.CalendarAiringEvent
import com.axiel7.anihyou.release.core.api.ReleasePresentationRepository
import com.axiel7.anihyou.release.core.api.ReleaseUiCalendarItem
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The list calendar comes in one piece: one range request instead of one per day, nothing shown before it is complete, and
 * a second visit in the same process shows the calendar of the first at once, without asking AniList again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CalendarWindowLoadingTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<CalendarViewModel>()
    private val rows = MutableStateFlow<List<ReleaseUiCalendarItem>>(emptyList())
    private val requests = mutableListOf<Triple<Long?, Long?, Boolean>>()
    private val media = mockk<MediaRepository>()
    private var now = Instant.parse("2026-12-06T18:00:00Z")

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        CalendarSessionCache.snapshot = null
        CalendarFocusMemory.reset()
    }

    @After fun teardown() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
        CalendarSessionCache.snapshot = null
        CalendarFocusMemory.reset()
    }

    /** The view models end inside the test: their midnight loop would keep runTest's final drain from ever ending. */
    private fun calendarTest(block: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        try { block() } finally { models.forEach { it.viewModelScope.cancel() } }
    }

    /** Runs what is due and a few seconds more; the view model's midnight loop keeps the scheduler never idle. */
    private fun TestScope.settle() {
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
    }

    private fun model(): CalendarViewModel {
        val preferences = mockk<DefaultPreferencesRepository> {
            every { calendarOnMyList } returns flowOf(null)
            every { userId } returns flowOf(1)
            every { displayAdult } returns flowOf(false)
            every { calendarShowAniListExtras } returns flowOf(false)
            every { calendarCombineTracks } returns flowOf(true)
        }
        val release = mockk<ReleasePresentationRepository> {
            every { observeCalendar(any(), any()) } returns rows
        }
        every {
            media.getCalendarAiringEventsPage(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            requests += Triple(firstArg<Long?>(), secondArg<Long?>(), arg<Boolean>(7))
            flowOf<PagedResult<CalendarAiringEvent>>(PagedResult.Success(emptyList(), arg<Int>(5), false))
        }
        every { media.getMediaByIdsPage(any(), any(), any()) } returns
            flowOf<PagedResult<com.axiel7.anihyou.core.network.fragment.ExploreMedia>>(PagedResult.Success(emptyList(), 1, false))
        return CalendarViewModel(media, preferences, mockk<ListPreferencesRepository>(relaxed = true), release,
            Clock.fixed(now, ZoneOffset.UTC)).also { models += it }
    }

    @Test fun theFirstWindowIsOneRangeRequestAndIsShownOnlyWhenComplete() = calendarTest {
        val vm = model()
        assertFalse("nothing is shown before the window is complete", vm.uiState.value.contentReady)
        settle()
        // Yesterday 00:00 to today 23:59 in one request, not one request per day.
        assertEquals(1, requests.size)
        val (from, to, network) = requests.single()
        assertTrue(to!! - from!! > 36 * 3600)
        assertFalse(network)
        val state = vm.uiState.value
        assertTrue(state.contentReady)
        assertFalse(state.isLoading)
        assertTrue(state.todayAnchorReady)
    }

    @Test fun aSecondVisitShowsTheKeptCalendarAtOnceAndDoesNotAskAgainWhileItIsFresh() = calendarTest {
        model()
        settle()
        assertEquals(1, requests.size)

        now = now.plusSeconds(120)
        val again = model()
        assertTrue("the kept calendar is shown in the first frame", again.uiState.value.contentReady)
        settle()
        assertEquals("a fresh calendar is not loaded again", 1, requests.size)
    }

    @Test fun aKeptCalendarOlderThanTenMinutesIsRenewedQuietlyFromTheNetwork() = calendarTest {
        model()
        settle()
        now = now.plusSeconds(15 * 60)
        val again = model()
        assertTrue(again.uiState.value.contentReady)
        settle()
        assertEquals(2, requests.size)
        assertTrue("the renewal asks the network", requests.last().third)
        assertTrue(again.uiState.value.contentReady)
    }

    @Test fun pullToRefreshKeepsTheRowsAndExchangesThemInOneStep() = calendarTest {
        val vm = model()
        settle()
        vm.refresh()
        // While the new window loads, the calendar stays ready (no placeholders, no empty list).
        assertTrue(vm.uiState.value.contentReady)
        assertTrue(vm.uiState.value.isLoading)
        settle()
        assertTrue(requests.last().third)
        assertFalse(vm.uiState.value.isLoading)
        assertFalse(vm.uiState.value.fetchFromNetwork)
    }
}
