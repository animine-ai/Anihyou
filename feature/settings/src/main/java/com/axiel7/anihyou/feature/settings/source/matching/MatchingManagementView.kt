package com.axiel7.anihyou.feature.settings.source.matching

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.axiel7.anihyou.core.domain.repository.SearchRepository
import com.axiel7.anihyou.core.model.media.localized
import com.axiel7.anihyou.core.ui.common.LocalNavActionManager
import com.axiel7.anihyou.core.ui.composables.media.MediaItemHorizontal
import kotlinx.coroutines.delay
import com.axiel7.anihyou.core.ui.composables.DefaultScaffoldWithSmallTopAppBar
import com.axiel7.anihyou.core.ui.composables.ListPreference
import com.axiel7.anihyou.core.ui.composables.PlainPreference
import com.axiel7.anihyou.core.ui.composables.PreferencesTitle
import com.axiel7.anihyou.core.ui.composables.preferenceShape
import com.axiel7.anihyou.core.ui.composables.singleShape
import com.axiel7.anihyou.core.ui.composables.common.BackIconButton
import com.axiel7.anihyou.core.ui.composables.common.CenteredMessage
import com.axiel7.anihyou.core.ui.composables.common.SearchPillField
import com.axiel7.anihyou.core.resources.R as CoreR
import kotlinx.collections.immutable.toImmutableList
import com.axiel7.anihyou.feature.settings.R
import com.axiel7.anihyou.release.core.api.*
import com.axiel7.anihyou.feature.settings.source.testTagPart
import org.koin.compose.koinInject
import org.koin.core.context.GlobalContext

@Composable
fun MatchingManagementView() {
    val repository = remember { GlobalContext.get().getOrNull<MatchingManagementRepository>() }
    if (repository == null) {
        MatchingManagementUnavailable()
        return
    }
    val searchRepository = koinInject<SearchRepository>()
    val model: MatchingManagementViewModel = viewModel(factory = remember(repository, searchRepository) {
        viewModelFactory { initializer { MatchingManagementViewModel(repository, AniListMatchingTargetSearch(searchRepository)) } }
    })
    val state by model.state.collectAsStateWithLifecycle()
    MatchingManagementScreen(state, model)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatchingManagementUnavailable() {
    val nav = LocalNavActionManager.current
    DefaultScaffoldWithSmallTopAppBar(title = stringResource(R.string.matching_title),
        navigationIcon = { BackIconButton(nav::goBack) }, scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()) { padding ->
        Text(stringResource(R.string.matching_unavailable), Modifier.padding(padding).padding(16.dp)
            .testTag("matching-unavailable"))
    }
}

/**
 * One page. What the user came for, the mappings, is the page itself: search and source filter at the top, then an
 * overview that says how many series are assigned and how many are open (with the action that assigns them), then the
 * open series, then the saved mappings. Maintenance (episode rules, matcher options when a matcher has any) is last.
 * Wide actions (rematch or remove everything) sit in the bar's menu, away from the entries. Feedback is a snackbar.
 * [startOnList] is kept for callers of the former two-page layout; it no longer changes anything.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatchingManagementScreen(state: MatchingManagementState, event: MatchingManagementEvent, startOnList: Boolean = false) {
    val editing = state.editor
    val assigning = state.unmatchedEditor
    val snackbar = remember { SnackbarHostState() }
    val noticeMessage = state.notice?.let { stringResource(noticeText(it)) }
    LaunchedEffect(state.notice) { noticeMessage?.let { snackbar.showSnackbar(it) } }
    // Picking the AniList entry is a page of its own (search field and posters like Discover), never a popup.
    if (editing != null) MappingEditor(state, editing, event)
    else if (assigning != null) UnmatchedEditor(state, assigning, event)
    else MatchingPage(state, event, snackbar)
    state.confirmation?.let { confirmation ->
        AlertDialog(onDismissRequest = event::dismissConfirmation,
            title = { Text(stringResource(if (confirmation.action == MappingAction.RESET) R.string.matching_reset else R.string.matching_rematch)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(scopeText(confirmation.scope, state))
                Text(stringResource(R.string.matching_confirm_count, confirmation.token.count))
                Text(stringResource(if (confirmation.action == MappingAction.RESET) R.string.matching_reset_help else R.string.matching_rematch_help),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } },
            confirmButton = { TextButton(onClick = event::confirm, enabled = confirmation.token.count > 0,
                modifier = Modifier.testTag("matching-confirm-action")) {
                // Only matching starts something; removing mappings and resetting the options just apply.
                Text(stringResource(if (confirmation.action == MappingAction.REMATCH) R.string.matching_start else R.string.matching_confirm))
            } },
            dismissButton = { TextButton(onClick = event::dismissConfirmation) { Text(stringResource(R.string.matching_cancel)) } })
    }
    if (state.confirmConfigurationReset) AlertDialog(onDismissRequest = event::dismissConfigurationReset,
        title = { Text(stringResource(R.string.matching_reset_configuration)) },
        text = { Text(stringResource(R.string.matching_configuration_reset_help)) },
        confirmButton = { TextButton(onClick = event::resetConfiguration) { Text(stringResource(R.string.matching_confirm)) } },
        dismissButton = { TextButton(onClick = event::dismissConfigurationReset) { Text(stringResource(R.string.matching_cancel)) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatchingPage(state: MatchingManagementState, event: MatchingManagementEvent, snackbar: SnackbarHostState) {
    val nav = LocalNavActionManager.current
    val unmatched = state.visibleUnmatched
    val idle = !state.busy && !state.preparing && state.confirmation == null
    val wideScope: MappingScope? = if (state.searching) null else state.query.source?.let { MappingScope.Source(it) } ?: MappingScope.All
    var menu by remember { mutableStateOf(false) }
    DefaultScaffoldWithSmallTopAppBar(title = stringResource(R.string.matching_list_title),
        navigationIcon = { BackIconButton(nav::goBack) }, snackbarHost = { SnackbarHost(snackbar) },
        actions = {
            if (wideScope != null) Box {
                IconButton(onClick = { menu = true }, enabled = idle, modifier = Modifier.testTag("matching-menu")) {
                    Icon(painterResource(CoreR.drawable.more_vert_24), contentDescription = stringResource(R.string.matching_menu))
                }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    val suffix = if (wideScope is MappingScope.All) "all" else "source"
                    DropdownMenuItem(text = { Text(stringResource(R.string.matching_menu_rematch)) },
                        leadingIcon = { Icon(painterResource(CoreR.drawable.refresh_24), contentDescription = null) },
                        modifier = Modifier.testTag("matching-rematch-$suffix"),
                        onClick = { menu = false; event.prepare(MappingAction.REMATCH, wideScope) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.matching_menu_reset), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(painterResource(CoreR.drawable.delete_24), contentDescription = null,
                            tint = MaterialTheme.colorScheme.error) },
                        modifier = Modifier.testTag("matching-reset-$suffix"),
                        onClick = { menu = false; event.prepare(MappingAction.RESET, wideScope) })
                }
            }
        },
        scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().testTag("matching-hub")) {
            LazyColumn(Modifier.fillMaxSize().testTag("matching-list"),
                contentPadding = PaddingValues(top = 8.dp, bottom = if (state.selected.isNotEmpty()) 152.dp else 24.dp)) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchPillField(value = state.query.text, onValueChange = event::search,
                            placeholder = stringResource(R.string.matching_search), enabled = !state.busy,
                            modifier = Modifier.testTag("matching-search"))
                        if (state.sourceFacets.size > 1 || state.query.source != null) SourceFilter(state, event)
                        if (state.loading || state.preparing) LinearProgressIndicator(Modifier.fillMaxWidth())
                        // A rematch started from the menu or the selection has no button of its own: its progress and stop stay here.
                        if (state.busy && state.activeRun == null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            state.progress?.let { Text(stringResource(R.string.matching_progress, it.completed, it.total),
                                style = MaterialTheme.typography.bodyMedium) }
                            OutlinedButton(onClick = event::cancel, modifier = Modifier.testTag("matching-cancel")) {
                                Text(stringResource(R.string.matching_cancel))
                            }
                        }
                    }
                }
                if (!state.searching) item { OverviewCard(state, event, idle) }
                if (unmatched.isNotEmpty()) {
                    item { PreferencesTitle(stringResource(R.string.matching_unmatched_title, unmatched.size)) }
                    itemsIndexed(unmatched.take(UNMATCHED_SHOWN), key = { _, series -> "unmatched-${series.source.testTagPart()}-${series.seriesKey}-${series.season}" }) { index, series ->
                        UnmatchedRow(series, enabled = !state.busy && !state.preparing,
                            shape = preferenceShape(index, minOf(unmatched.size, UNMATCHED_SHOWN)), onClick = { event.openUnmatched(series) })
                    }
                }
                if (!state.loading && state.page.total == 0 && unmatched.isEmpty()) item {
                    Box(Modifier.fillParentMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                        CenteredMessage(
                            iconRes = if (state.searching) CoreR.drawable.search_24 else CoreR.drawable.format_list_bulleted_24,
                            text = if (state.searching) stringResource(R.string.matching_no_results, state.query.text.trim())
                            else stringResource(R.string.matching_empty),
                            modifier = Modifier.testTag(if (state.searching) "matching-no-results" else "matching-empty"),
                        )
                    }
                }
                if (state.page.total > 0) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { PreferencesTitle(stringResource(R.string.matching_assigned_title, state.page.total)) }
                            // Only a search or filter makes the count differ from the overview's; then it says so.
                            if (state.page.total != state.page.scopeTotal) Text(
                                stringResource(R.string.matching_list_count, state.page.total, state.page.scopeTotal),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 24.dp).testTag("matching-count"))
                        }
                    }
                    itemsIndexed(state.page.entries, key = { _, entry -> entry.id }) { index, entry ->
                        MappingRow(entry, selected = entry.id in state.selected, enabled = !state.busy && !state.preparing,
                            shape = preferenceShape(index, state.page.entries.size),
                            onClick = { event.open(entry) }, onSelect = { event.select(entry, it) })
                    }
                    item { MappingPager(state, event) }
                }
                if (state.recentResults.isNotEmpty()) item {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                        Text(stringResource(R.string.matching_results), style = MaterialTheme.typography.titleSmall)
                        state.recentResults.forEach { result ->
                            Text("${result.entryId}: ${stringResource(outcomeText(result.outcome))}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (!state.searching) maintenance(state, event)
            }
            if (state.selected.isNotEmpty()) SelectionBar(state, event, idle,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
        }
    }
}

/** How many series are assigned and how many are open, and the one action that assigns the open ones. */
@Composable
private fun OverviewCard(state: MatchingManagementState, event: MatchingManagementEvent, idle: Boolean) {
    val open = state.scopedUnmatched.size
    ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().testTag("matching-overview")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Stat(state.page.scopeTotal, stringResource(R.string.matching_stat_assigned), MaterialTheme.colorScheme.onSurface)
                Stat(open, stringResource(R.string.matching_stat_open),
                    if (open > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open == 0) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(CoreR.drawable.check_circle_24), contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.matching_unmatched_empty), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (open > 0 || running(state, MatchRun.MATCH) || running(state, MatchRun.SEARCH)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val matching = running(state, MatchRun.MATCH)
                    // While a run goes on, its own button shows it and a second tap stops it.
                    FilledTonalButton(onClick = event::matchNow, enabled = idle || matching,
                        modifier = Modifier.testTag("matching-match-now")) {
                        if (matching) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Icon(painterResource(CoreR.drawable.refresh_24), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (matching) R.string.matching_stop else R.string.matching_match_now_short))
                    }
                    val searching = running(state, MatchRun.SEARCH)
                    TextButton(onClick = event::searchNow, enabled = (idle && open > 0) || searching,
                        modifier = Modifier.testTag("matching-search-now")) {
                        if (searching) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                        Text(stringResource(if (searching) R.string.matching_stop else R.string.matching_search_now_short))
                    }
                }
                Text(stringResource(R.string.matching_search_now_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.lastMatched?.let { matched ->
                Text(stringResource(R.string.matching_matched_now, matched), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("matching-matched-now"))
            }
        }
    }
}

@Composable
private fun Stat(value: Int, label: String, color: Color) {
    Column {
        Text(value.toString(), style = MaterialTheme.typography.headlineMedium, color = color)
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UnmatchedRow(series: UnmatchedSeries, enabled: Boolean, shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit) {
    Card(onClick = onClick, enabled = enabled, shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 1.dp).fillMaxWidth()
            .testTag("unmatched-row-${series.seriesKey}-${series.season}")) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(series.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(series.sourceLabel.takeIf { it.isNotBlank() },
                    stringResource(R.string.matching_unmatched_season, series.season)).filterNotNull().joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                series.suggestion?.let { suggestion ->
                    Text(suggestion.heldBySeason?.let { stringResource(R.string.matching_unmatched_suggestion_held, suggestion.title, it) }
                        ?: stringResource(R.string.matching_unmatched_suggestion, suggestion.title),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp).testTag("unmatched-suggestion-${series.seriesKey}-${series.season}"))
                }
            }
            Icon(painterResource(CoreR.drawable.add_link_24), contentDescription = stringResource(R.string.matching_assign),
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp).size(20.dp))
        }
    }
}

@Composable
private fun MappingRow(
    entry: ManagedMapping, selected: Boolean, enabled: Boolean, shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit, onSelect: (Boolean) -> Unit,
) {
    Card(onClick = onClick, enabled = enabled, shape = shape,
        colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 1.dp).fillMaxWidth().testTag("mapping-row-${entry.id}")) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 4.dp)) { MappingIdentity(entry) }
            val selectionLabel = stringResource(R.string.matching_select_entry,
                entry.sourceTitle?.takeIf { it.isNotBlank() } ?: entry.sourceIdentity, entry.sourceLabel, entry.partLabel)
            Checkbox(checked = selected, onCheckedChange = onSelect, enabled = enabled,
                modifier = Modifier.testTag("mapping-select-${entry.id}").semantics { contentDescription = selectionLabel })
        }
    }
}

/** Episode rules and, only when the matcher has any, its options: things done now and then, so they come last. */
private fun androidx.compose.foundation.lazy.LazyListScope.maintenance(state: MatchingManagementState, event: MatchingManagementEvent) {
    item { PreferencesTitle(stringResource(R.string.matching_maintenance)) }
    val rows = 1 + state.options.size + if (state.options.isNotEmpty()) 1 else 0
    item {
        val checked = state.episodeRules.checkedAt?.let {
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(it))
        }
        PlainPreference(title = stringResource(R.string.malsync_rules_update),
            subtitle = checked?.let { stringResource(R.string.malsync_rules_last_checked, it) }
                ?: stringResource(R.string.malsync_rules_description),
            icon = CoreR.drawable.refresh_24,
            enabled = !state.busy && !state.preparing && !state.episodeRules.checking,
            isLoading = state.episodeRules.checking,
            onClick = event::updateEpisodeRules, shape = preferenceShape(0, rows),
            modifier = Modifier.testTag("matching-update-episode-rules"))
    }
    if (!state.episodeRules.checking && state.episodeRules.completed) item {
        Text(stringResource(R.string.malsync_rules_result, state.episodeRules.updated, state.episodeRules.failed),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).testTag("matching-episode-rules-result"))
    }
    itemsIndexed(state.options, key = { _, option -> option.key }) { index, option ->
        ListPreference(title = option.label, values = option.choices.toImmutableList(),
            icon = CoreR.drawable.settings_24,
            preferenceValue = option.value, onValueChange = { event.setOption(option.key, it) },
            shape = preferenceShape(index + 1, rows))
    }
    if (state.options.isNotEmpty()) item {
        PlainPreference(title = stringResource(R.string.matching_reset_configuration),
            icon = CoreR.drawable.refresh_24, enabled = !state.busy, onClick = event::askConfigurationReset,
            shape = preferenceShape(rows - 1, rows),
            modifier = Modifier.testTag("matching-reset-configuration"))
    }
}

/** What can be done to the ticked mappings, as a bar over the list: matching again, removing, or letting go. */
@Composable
private fun SelectionBar(state: MatchingManagementState, event: MatchingManagementEvent, enabled: Boolean, modifier: Modifier) {
    val scope = MappingScope.Entries(state.selected.mapValues { it.value.revision })
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 3.dp, shadowElevation = 6.dp, modifier = modifier.fillMaxWidth().testTag("matching-selection-bar")) {
        // Two lines: German labels are long, and a single row squeezed the count into one letter per line.
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.matching_selection_count, state.selected.size), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1, modifier = Modifier.weight(1f))
                IconButton(onClick = event::clearSelection, enabled = enabled, modifier = Modifier.testTag("matching-clear-selection")) {
                    Icon(painterResource(CoreR.drawable.close_24), contentDescription = stringResource(R.string.matching_clear_selection))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { event.prepare(MappingAction.REMATCH, scope) }, enabled = enabled,
                    modifier = Modifier.testTag("matching-rematch-selection")) { Text(stringResource(R.string.matching_rematch), maxLines = 1) }
                TextButton(onClick = { event.prepare(MappingAction.RESET, scope) }, enabled = enabled,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("matching-reset-selection")) { Text(stringResource(R.string.matching_reset), maxLines = 1) }
            }
        }
    }
}

/** Previous and next page of the saved mappings, below them, only when there is more than one page. */
@Composable
private fun MappingPager(state: MatchingManagementState, event: MatchingManagementEvent) {
    val hasPrevious = state.query.offset > 0
    val hasNext = state.query.offset + state.page.entries.size < state.page.total
    if (!hasPrevious && !hasNext) return
    val pages = (state.page.total + state.query.limit - 1) / state.query.limit
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { event.page(state.query.offset - state.query.limit) },
            enabled = hasPrevious && !state.busy && !state.loading,
            modifier = Modifier.testTag("matching-previous")) { Text(stringResource(R.string.matching_previous)) }
        Text(stringResource(R.string.matching_page, state.query.offset / state.query.limit + 1, pages),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
        TextButton(onClick = { event.page(state.query.offset + state.query.limit) },
            enabled = hasNext && !state.busy && !state.loading,
            modifier = Modifier.testTag("matching-next")) { Text(stringResource(R.string.matching_next)) }
    }
}

@Composable
private fun SourceFilter(state: MatchingManagementState, event: MatchingManagementEvent) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val label = state.sourceFacets.singleOrNull { it.key == state.query.source }?.label
            ?: state.query.source?.sourceId ?: stringResource(R.string.matching_all_sources)
        AssistChip(onClick = { expanded = true }, enabled = !state.busy, modifier = Modifier.testTag("matching-source-filter"),
            label = { Text(label) },
            leadingIcon = { Icon(painterResource(CoreR.drawable.filter_list_24), contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize)) },
            trailingIcon = { Icon(painterResource(CoreR.drawable.arrow_drop_down_24), contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize)) })
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.matching_all_sources)) }, onClick = { expanded = false; event.filter(null) })
            state.sourceFacets.forEach { facet ->
                DropdownMenuItem(text = { Text("${facet.label} · ${facet.key.sourceId} / ${facet.key.extensionId} (${facet.count})") }, onClick = { expanded = false; event.filter(facet.key) })
            }
        }
    }
}

@Composable
private fun MappingIdentity(entry: ManagedMapping) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Text(entry.sourceTitle?.takeIf { it.isNotBlank() } ?: stringResource(R.string.matching_source_id, entry.sourceIdentity),
        style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(CoreR.drawable.arrow_forward_20), contentDescription = null, tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 4.dp).size(14.dp))
        // The AniList number only when there is no title to show; it is noise next to one.
        Text(entry.targetTitle?.takeIf { it.isNotBlank() } ?: "AniList #${entry.mediaId}",
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(top = 2.dp)) {
        Text(listOf(entry.sourceLabel.ifBlank { stringResource(R.string.matching_unknown_source) },
            entry.partLabel.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        // Only the user's own decisions are marked; an accepted automatic match is the normal case and says nothing.
        if (entry.manual) Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(50)) {
            Text(stringResource(R.string.matching_manual_badge), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
        }
    }
}

@Composable
private fun ScopeActions(
    label: String, enabled: Boolean, scope: MappingScope, event: MatchingManagementEvent, tag: String,
    onClear: (() -> Unit)? = null,
) {
    // Grouped rounded rows like the original settings pages; removing is marked by the error tint of its icon only.
    val count = if (onClear != null) 3 else 2
    PreferencesTitle(label)
    PlainPreference(title = stringResource(R.string.matching_rematch), icon = CoreR.drawable.refresh_24, enabled = enabled,
        onClick = { event.prepare(MappingAction.REMATCH, scope) }, shape = preferenceShape(0, count),
        modifier = Modifier.testTag("matching-rematch-$tag"))
    PlainPreference(title = stringResource(R.string.matching_reset), icon = CoreR.drawable.delete_24,
        iconTint = MaterialTheme.colorScheme.error, enabled = enabled,
        onClick = { event.prepare(MappingAction.RESET, scope) }, shape = preferenceShape(1, count),
        modifier = Modifier.testTag("matching-reset-$tag"))
    if (onClear != null) PlainPreference(title = stringResource(R.string.matching_clear_selection), icon = CoreR.drawable.close_24,
        enabled = enabled, onClick = onClear, shape = preferenceShape(2, count),
        modifier = Modifier.testTag("matching-clear-selection"))
}

private fun running(state: MatchingManagementState, run: MatchRun) = state.busy && state.activeRun == run

@Composable
private fun MappingEditor(state: MatchingManagementState, entry: ManagedMapping, event: MatchingManagementEvent) {
    TargetPickerPage(state, title = stringResource(R.string.matching_edit), tag = "mapping-editor",
        confirmLabel = stringResource(R.string.matching_save_target), confirmTag = "matching-save-target",
        onClose = event::closeEditor, onConfirm = event::correct, event = event,
        header = {
            MappingIdentity(entry)
            Text(entry.sourceIdentity, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        footer = {
            ScopeActions(stringResource(R.string.matching_scope_entry), !state.busy && !state.preparing,
                MappingScope.Entries(mapOf(entry.id to entry.revision)), event, "entry")
        })
}

@Composable
private fun UnmatchedEditor(state: MatchingManagementState, series: UnmatchedSeries, event: MatchingManagementEvent) {
    TargetPickerPage(state, title = stringResource(R.string.matching_assign_title), tag = "unmatched-editor",
        confirmLabel = stringResource(R.string.matching_assign), confirmTag = "matching-assign-target",
        onClose = event::closeUnmatched, onConfirm = event::assign, event = event,
        header = {
            Text(series.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(series.sourceLabel.takeIf { it.isNotBlank() },
                stringResource(R.string.matching_unmatched_season, series.season)).filterNotNull().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            // For a season the source cuts out of a longer AniList entry (AniWorld's Black Clover season 2 is episodes 52 to 102).
            OutlinedTextField(value = state.firstEpisode, onValueChange = event::firstEpisode, singleLine = true,
                enabled = !state.busy, shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text(stringResource(R.string.matching_first_episode)) },
                supportingText = { Text(stringResource(R.string.matching_first_episode_hint)) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("matching-first-episode"))
        })
}

/**
 * Manual matching as a page: the pill search field and the poster rows of Discover, without tags and filters. The search
 * starts by itself shortly after typing stops (and at once on the keyboard's search key); choosing a row only marks it,
 * the button at the bottom saves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetPickerPage(
    state: MatchingManagementState, title: String, tag: String, confirmLabel: String, confirmTag: String,
    onClose: () -> Unit, onConfirm: () -> Unit, event: MatchingManagementEvent,
    header: @Composable ColumnScope.() -> Unit, footer: @Composable ColumnScope.() -> Unit = {},
) {
    BackHandler(enabled = !state.busy, onBack = onClose)
    LaunchedEffect(state.targetQuery) {
        if (state.targetQuery.isNotBlank() && state.targets.isEmpty() && !state.targetLoading) {
            delay(600)
            event.findTargets(false)
        }
    }
    DefaultScaffoldWithSmallTopAppBar(title = title, modifier = Modifier.testTag(tag),
        navigationIcon = { BackIconButton(onClose) }, scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                header()
            }
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SearchPillField(value = state.targetQuery, onValueChange = event::targetQuery, enabled = !state.busy,
                    placeholder = stringResource(R.string.matching_target_search),
                    onSearch = { if (state.targetQuery.isNotBlank()) event.findTargets(false) },
                    modifier = Modifier.testTag("matching-target-search"))
            }
            if (state.targetLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            state.notice?.let {
                Text(stringResource(noticeText(it)), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).testTag("matching-notice"))
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("matching-target-list")) {
                items(state.targets, key = { it.id }) { target ->
                    TargetRow(target, chosen = state.chosenTarget == target, enabled = !state.busy,
                        onClick = { event.choose(target) })
                }
                if (state.hasMoreTargets) item {
                    TextButton(onClick = { event.findTargets(true) }, enabled = !state.busy && !state.targetLoading,
                        modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.matching_next)) }
                }
                item { Column { footer() } }
            }
            Button(onClick = onConfirm, enabled = !state.busy && state.chosenTarget != null,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).navigationBarsPadding()
                    .testTag(confirmTag)) { Text(confirmLabel) }
        }
    }
}

@Composable
private fun TargetRow(target: MappingTarget, chosen: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val infos = listOfNotNull(target.format?.localized(), target.year?.toString(),
        target.episodes?.takeIf { it > 0 }?.let { pluralStringResource(CoreR.plurals.num_episodes, it, it) },
        "#${target.id}")
    val badge: (@Composable RowScope.() -> Unit)? = if (chosen) {
        { Icon(painterResource(CoreR.drawable.check_24), contentDescription = null, modifier = Modifier.size(18.dp)) }
    } else null
    Surface(color = if (chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        shape = MaterialTheme.shapes.large, modifier = Modifier.padding(horizontal = 8.dp).fillMaxWidth()
            .testTag("mapping-target-${target.id}")) {
        MediaItemHorizontal(title = target.title, imageUrl = target.imageUrl, blurImage = false,
            subtitle1 = { Text(infos.joinToString(" · "), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant) },
            status = null, topBadgeContent = badge, onClick = { if (enabled) onClick() })
    }
}

/** Rendering cap only. The repository supplies the complete unmatched list; filter before this cap. */
private const val UNMATCHED_SHOWN = 150

@Composable
private fun scopeText(scope: MappingScope, state: MatchingManagementState): String = when (scope) {
    MappingScope.All -> stringResource(R.string.matching_scope_all)
    is MappingScope.Source -> stringResource(R.string.matching_scope_source,
        "${state.sourceFacets.singleOrNull { it.key == scope.key }?.label ?: scope.key.sourceId} · ${scope.key.sourceId} / ${scope.key.extensionId}")
    is MappingScope.Entries -> stringResource(R.string.matching_scope_selected, scope.revisions.size)
}
private fun noticeText(notice: MatchingNotice) = when (notice) {
    MatchingNotice.APPLIED -> R.string.matching_applied
    MatchingNotice.STALE -> R.string.matching_stale
    MatchingNotice.FAILED -> R.string.matching_failed
    MatchingNotice.CANCELLED -> R.string.matching_cancelled
    MatchingNotice.FINISHED -> R.string.matching_finished
    MatchingNotice.SELECTION_LIMIT -> R.string.matching_selection_limit
}
private fun outcomeText(outcome: MappingRematchOutcome?) = when (outcome) {
    MappingRematchOutcome.REPLACED -> R.string.matching_replaced
    MappingRematchOutcome.RETAINED -> R.string.matching_retained
    MappingRematchOutcome.STALE -> R.string.matching_stale
    else -> R.string.matching_failed
}
