package com.axiel7.anihyou.feature.calendar

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.axiel7.anihyou.core.resources.R
import com.axiel7.anihyou.core.ui.common.LocalBlurAdult
import com.axiel7.anihyou.core.ui.common.LocalNavActionManager
import com.axiel7.anihyou.core.ui.composables.DefaultScaffoldWithSmallTopAppBar
import com.axiel7.anihyou.core.ui.composables.common.BackIconButton
import com.axiel7.anihyou.core.ui.composables.common.CenteredMessage
import com.axiel7.anihyou.core.ui.composables.common.SearchPillField
import com.axiel7.anihyou.core.ui.composables.media.MediaItemHorizontal
import com.axiel7.anihyou.release.core.api.ExtensionPostponementNotice
import com.axiel7.anihyou.release.core.extension.ObservationInstallmentKind
import com.axiel7.anihyou.release.core.extension.ObservationScheduleMarker
import com.axiel7.anihyou.release.core.extension.ObservationTrack
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun PostponementsView(
    modifier: Modifier = Modifier,
) {
    val model: PostponementsViewModel = koinViewModel()
    val state by model.uiState.collectAsStateWithLifecycle()
    PostponementsViewContent(
        state, modifier, onRefresh = model::refresh, onSearch = model::search, onFilter = model::filter,
    )
}

@OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)
@Composable
fun PostponementsViewContent(
    state: PostponementsUiState,
    modifier: Modifier = Modifier,
    onRefresh: () -> Unit = {},
    onSearch: (String) -> Unit = {},
    onFilter: (ObservationScheduleMarker?) -> Unit = {},
) {
    val nav = LocalNavActionManager.current
    val pullState = rememberPullToRefreshState()
    // Back first clears a running search, as in the other lists of the app.
    BackHandler(enabled = state.query.isNotBlank()) { onSearch("") }

    // The relative times ("5 minutes ago") follow the clock while the screen is open.
    val now by produceState(Instant.now()) {
        while (true) {
            delay(30_000)
            value = Instant.now()
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val dayFormat = remember(locale) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMM"), locale)
    }
    // "New" marks what came after the first listing this device saw, so a first start does not mark everything.
    val baseline = remember(state.notices, state.history) {
        (state.notices + state.history).mapNotNull { it.firstSeenAt }.minOrNull()
    }
    val isNew = { notice: ExtensionPostponementNotice ->
        val seen = notice.firstSeenAt
        seen != null && baseline != null && seen.isAfter(baseline) && Duration.between(seen, now) < NEW_FOR
    }
    // SUB and DUB of the same change are one row; the parsed date change replaces the raw source line.
    val (assigned, unassigned) = remember(state.notices) {
        state.notices.groupedChanges().partition { it.notice.mediaId != null }
    }
    val history = remember(state.history) { state.history.groupedChanges() }

    DefaultScaffoldWithSmallTopAppBar(
        title = stringResource(R.string.postponements),
        navigationIcon = { BackIconButton(nav::goBack) },
        scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(),
        modifier = modifier,
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            state = pullState,
            // The same expressive indicator as the lists of the rest of the app.
            indicator = {
                PullToRefreshDefaults.LoadingIndicator(
                    state = pullState,
                    isRefreshing = state.isRefreshing,
                    modifier = Modifier.align(Alignment.TopCenter).testTag("postponements-refreshing"),
                )
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().testTag("postponements-list"),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                ) {
                    // A plain search field at the head of the list, the same as on the other pages: no toggle, no
                    // second close symbol, and it scrolls away with the list. The field's own clear symbol empties it.
                    if (state.totalNotices > 0 || state.query.isNotBlank()) item(key = "postponements-search") {
                        // The pill sizes itself to the full width it is given, so the margin belongs to a box around it.
                        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)) {
                            SearchPillField(
                                value = state.query,
                                onValueChange = onSearch,
                                placeholder = stringResource(R.string.postponements_search),
                                modifier = Modifier.testTag("postponements-search"),
                            )
                        }
                    }
                    if (state.markerCounts.size > 1) item(key = "postponements-filters") {
                        MarkerFilters(state, onFilter)
                    }
                    item(key = "postponements-status") { StatusLine(state, now, showCount = state.markerCounts.size <= 1) }

                    if (state.notices.isEmpty()) {
                        item(key = "postponements-empty") {
                            val searching = state.query.isNotBlank() && state.totalNotices > 0
                            Box(
                                Modifier.fillParentMaxWidth()
                                    .then(if (history.isEmpty()) Modifier.fillParentMaxHeight(0.7f) else Modifier.padding(vertical = 32.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                CenteredMessage(
                                    iconRes = if (searching) R.drawable.search_24 else R.drawable.schedule_24,
                                    text = if (searching) stringResource(R.string.postponements_no_results, state.query.trim())
                                    else stringResource(R.string.postponements_empty),
                                    modifier = Modifier.testTag("postponements-empty"),
                                )
                            }
                        }
                    }

                    // Every notice of the source is listed; the ones with an AniList binding show its cover and open its
                    // details, the others show the source title only and come last, under their own heading.
                    val sections = listOf(assigned, unassigned, history).count { it.isNotEmpty() }
                    if (assigned.isNotEmpty() && sections > 1) sectionHeader(
                        "postponements-section-current", R.string.postponements_section_current, count = assigned.size,
                    )
                    notices(assigned, state, dayFormat, now, isNew, past = false) { notice -> notice.mediaId?.let(nav::toMediaDetails) }
                    if (unassigned.isNotEmpty()) {
                        if (sections > 1) sectionHeader(
                            "postponements-section-unassigned", R.string.postponements_unassigned,
                            count = unassigned.size, hint = R.string.postponements_unassigned_hint,
                        )
                        notices(unassigned, state, dayFormat, now, isNew, past = false) { }
                    }
                    if (history.isNotEmpty()) {
                        sectionHeader("postponements-section-past", R.string.postponements_section_past, count = history.size)
                        notices(history, state, dayFormat, now, { false }, past = true) { notice ->
                            notice.mediaId?.let(nav::toMediaDetails)
                        }
                    }
                }
        }
    }
}

@Composable
private fun StatusLine(state: PostponementsUiState, now: Instant, showCount: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val (text, color) = when {
            state.isRefreshing -> stringResource(R.string.postponements_refreshing) to MaterialTheme.colorScheme.primary
            state.refreshTimedOut -> stringResource(R.string.postponements_refresh_timeout) to MaterialTheme.colorScheme.error
            state.observedAt != null -> state.observedAt.updatedText(now) to MaterialTheme.colorScheme.onSurfaceVariant
            else -> null to Color.Unspecified
        }
        if (text != null) {
            Icon(
                painter = painterResource(if (state.refreshTimedOut && !state.isRefreshing) R.drawable.error_20 else R.drawable.schedule_20),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = color,
                modifier = Modifier.weight(1f).testTag("postponements-updated"),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (showCount && state.totalNotices > 0) {
            Text(
                text = pluralStringResource(R.plurals.postponements_count, state.totalNotices, state.totalNotices),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Instant.updatedText(now: Instant): String =
    if (Duration.between(this, now) < Duration.ofMinutes(1)) stringResource(R.string.postponements_updated_just_now)
    else stringResource(
        R.string.postponements_last_updated,
        // Inside a sentence: Android writes "Vor 7 Minuten" for German, the sentence needs "vor 7 Minuten".
        DateUtils.getRelativeTimeSpanString(toEpochMilli(), now.toEpochMilli(), DateUtils.MINUTE_IN_MILLIS).toString()
            .replaceFirstChar { it.lowercase() },
    )

@Composable
private fun MarkerFilters(state: PostponementsUiState, onFilter: (ObservationScheduleMarker?) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).testTag("postponements-filters"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = state.markerFilter == null,
            onClick = { onFilter(null) },
            label = { Text("${stringResource(R.string.postponements_filter_all)} · ${state.markerCounts.values.sum()}") },
        )
        MARKER_ORDER.filter { it in state.markerCounts }.forEach { marker ->
            FilterChip(
                selected = state.markerFilter == marker,
                onClick = { onFilter(marker) },
                label = { Text("${marker.label()} · ${state.markerCounts.getValue(marker)}") },
            )
        }
    }
}

private fun LazyListScope.sectionHeader(key: String, title: Int, count: Int, hint: Int? = null) {
    item(key = key) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).testTag(key)) {
            Text(
                text = "${stringResource(title)} · $count",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (hint != null) Text(
                text = stringResource(hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun LazyListScope.notices(
    rows: List<NoticeRow>,
    state: PostponementsUiState,
    dayFormat: DateTimeFormatter,
    now: Instant,
    isNew: (ExtensionPostponementNotice) -> Boolean,
    past: Boolean,
    onOpen: (ExtensionPostponementNotice) -> Unit,
) {
    items(
        items = rows,
        // A change that went and came back is the same row; the history gets its own keys so both can never clash.
        key = { (if (past) "past:" else "now:") + it.key },
    ) { row ->
        val notice = row.notice
        val details = notice.mediaId?.let(state.metadata::get)
        val fresh = row.notices.any(isNew)
        Box(Modifier.animateItem().alpha(if (past) PAST_ALPHA else 1f)) {
            MediaItemHorizontal(
                title = details?.title?.takeIf { it.isNotBlank() } ?: notice.title,
                imageUrl = details?.cover,
                blurImage = LocalBlurAdult.current && details?.adult == true,
                subtitle1 = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MarkerPill(notice.marker)
                        Text(
                            notice.coordinatesLabel(row.tracks),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                subtitle2 = when {
                    row.change != null -> { { DateChange(row.change, notice.marker, now, dayFormat) } }
                    !notice.rawText.isNullOrBlank() -> { {
                        Text(notice.rawText!!, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    } }
                    else -> null
                },
                subtitle3 = (if (past) notice.goneAt else notice.firstSeenAt)?.let { at ->
                    {
                        Text(
                            text = stringResource(
                                if (past) R.string.postponements_gone_since else R.string.postponements_since,
                                at.atZone(ZoneId.systemDefault()).format(dayFormat),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                topBadgeContent = if (fresh) {
                    {
                        Text(
                            stringResource(R.string.postponements_new),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                } else null,
                topBadgeBackgroundColor = MaterialTheme.colorScheme.primary,
                onClick = { onOpen(notice) },
            )
        }
    }
}

/** The old day struck through, the new day in bold, and by how much it moved; an explanation of the source below. */
@Composable
private fun DateChange(change: PostponementChange, marker: ObservationScheduleMarker, now: Instant, dayFormat: DateTimeFormatter) {
    val locale = LocalConfiguration.current.locales[0]
    val year = now.atZone(ZoneId.systemDefault()).year
    // The year only where it is not this one, or where the change crosses a new year.
    val format = if (change.from.year != year || change.to.year != year) remember(locale) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMy"), locale)
    } else dayFormat
    val from = change.from.format(format)
    val to = change.to.format(format)
    // Only a shift in the direction the marker says: a source typo that moves a postponement backwards gets no number.
    val shift = change.days.takeIf {
        (marker == ObservationScheduleMarker.POSTPONED && it > 0) || (marker == ObservationScheduleMarker.RESCHEDULED && it != 0L)
    }
    val described = stringResource(R.string.postponements_change_description, from, to)
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = described }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = from,
                style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.LineThrough),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                painter = painterResource(R.drawable.arrow_forward_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = to,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (shift != null) {
                val signed = (if (shift > 0) "+" else "\u2212") + kotlin.math.abs(shift)
                Text(
                    text = pluralStringResource(R.plurals.postponements_shift_days, kotlin.math.abs(shift).toInt(), signed),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
        change.rest?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One row of the list: the notices of one change, whose tracks differ only. */
private data class NoticeRow(
    val notices: List<ExtensionPostponementNotice>,
    val change: PostponementChange?,
) {
    val notice: ExtensionPostponementNotice get() = notices.first()
    val tracks: List<ObservationTrack> get() = notices.map { it.track }.distinct().sortedBy { it.ordinal }
    val key: String get() = notices.joinToString("|") { it.presentationKey }
}

private fun List<ExtensionPostponementNotice>.groupedChanges(): List<NoticeRow> {
    val rows = LinkedHashMap<List<Any?>, MutableList<ExtensionPostponementNotice>>()
    val changes = HashMap<List<Any?>, PostponementChange?>()
    forEach { notice ->
        val change = PostponementChange.parse(notice.rawText)
        // Merged only when everything but the track matches, the stated change included; otherwise they stay apart.
        val identity = listOf(
            notice.mediaId ?: notice.title, notice.providerSeriesKey, notice.sourceSeason, notice.installmentNumber,
            notice.installmentKind, notice.marker, change?.from, change?.to, change?.rest,
            if (change == null) notice.rawText else null, notice.goneAt != null,
        )
        rows.getOrPut(identity) { mutableListOf() }.add(notice)
        changes[identity] = change
    }
    return rows.map { (identity, notices) -> NoticeRow(notices, changes[identity]) }
}

/** The kind of change as a colored pill: postponed, new date or cancelled read apart at a glance. */
@Composable
private fun MarkerPill(marker: ObservationScheduleMarker) {
    val (container, content) = when (marker) {
        ObservationScheduleMarker.POSTPONED ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        ObservationScheduleMarker.RESCHEDULED ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        ObservationScheduleMarker.CANCELLED ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        ObservationScheduleMarker.NONE, ObservationScheduleMarker.UNKNOWN -> return
    }
    Surface(shape = RoundedCornerShape(8.dp), color = container, contentColor = content) {
        Text(
            text = marker.label(),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun ObservationScheduleMarker.label(): String = when (this) {
    ObservationScheduleMarker.POSTPONED -> stringResource(R.string.postponements_postponed)
    ObservationScheduleMarker.RESCHEDULED -> stringResource(R.string.postponements_rescheduled)
    ObservationScheduleMarker.CANCELLED -> stringResource(R.string.postponements_cancelled)
    ObservationScheduleMarker.NONE, ObservationScheduleMarker.UNKNOWN -> ""
}

@Composable
private fun ExtensionPostponementNotice.coordinatesLabel(tracks: List<ObservationTrack>): String = buildList {
    sourceSeason?.let { add(stringResource(R.string.postponements_season, it)) }
    installmentNumber?.let {
        add(stringResource(when (installmentKind) {
            ObservationInstallmentKind.EPISODE -> R.string.postponements_episode
            ObservationInstallmentKind.FILM -> R.string.postponements_film
            ObservationInstallmentKind.SPECIAL, ObservationInstallmentKind.UNKNOWN -> R.string.postponements_installment
        }, it))
    }
    add(
        tracks.map { track ->
            when (track) {
                ObservationTrack.DE_SUB -> "SUB"
                ObservationTrack.DE_DUB -> "DUB"
                ObservationTrack.UNKNOWN -> stringResource(R.string.postponements_track_unknown)
            }
        }.joinToString(" + "),
    )
}.joinToString(" · ")

private val MARKER_ORDER = listOf(
    ObservationScheduleMarker.POSTPONED,
    ObservationScheduleMarker.RESCHEDULED,
    ObservationScheduleMarker.CANCELLED,
)
private val NEW_FOR: Duration = Duration.ofHours(48)
private const val PAST_ALPHA = 0.62f
