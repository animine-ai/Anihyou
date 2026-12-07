package com.axiel7.anihyou.feature.settings.source

import com.axiel7.anihyou.core.ui.composables.common.CenteredMessage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import com.axiel7.anihyou.core.ui.composables.preferenceShape
import com.axiel7.anihyou.core.ui.composables.common.SearchPillField
import com.axiel7.anihyou.release.core.matching.SearchTitleFolding
import com.axiel7.anihyou.core.resources.R as CoreR
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.pluralStringResource
import com.axiel7.anihyou.release.core.source.usableExtension
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.axiel7.anihyou.core.ui.composables.PreferencesTitle
import com.axiel7.anihyou.core.ui.composables.singleShape
import com.axiel7.anihyou.feature.settings.R
import com.axiel7.anihyou.release.core.source.AddExtensionSourceResult
import com.axiel7.anihyou.release.core.source.UnverifiedSourcePreview
import com.axiel7.anihyou.release.core.source.ExtensionPreferences
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import com.axiel7.anihyou.release.core.source.ExtensionSource
import com.axiel7.anihyou.release.core.source.ExtensionSourceFailure
import com.axiel7.anihyou.release.core.source.ExtensionSourceStatus
import com.axiel7.anihyou.release.core.source.ExtensionUpdateFailure
import com.axiel7.anihyou.release.core.source.ExtensionUpdateState
import com.axiel7.anihyou.release.core.source.SourceExtension
import com.axiel7.anihyou.release.core.source.selectionKey

@Composable
fun ExtensionSourcesSettingsSection(
    uiState: ExtensionSourcesUiState,
    event: ExtensionSourcesEvent,
    /** The query of a search field the caller pins itself; null keeps the field at the top of this section. */
    pinnedQuery: String? = null,
) {
    var ownQuery by rememberSaveable { mutableStateOf("") }
    val query = pinnedQuery ?: ownQuery
    var showAdd by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.trustPrompt, uiState.addResult) {
        if (uiState.trustPrompt != null || uiState.addResult is AddExtensionSourceResult.Added ||
            uiState.addResult is AddExtensionSourceResult.Duplicate) showAdd = false
    }
    val activeKey = uiState.productPolicy.activeReleaseSource
    val all = uiState.sources.flatMap { source -> source.extensions.map { extension -> source to extension } }
    val entries = all.filter { (source, extension) -> SearchTitleFolding.matches(query, extension.displayName, extension.extensionId,
        extension.version, repositoryHost(source.url), extension.supportedTracks.joinToString(" ")) }
    // The active source first, then what needs a tap (an update, a failure), then by name: the list reads top down.
    val active = entries.filter { it.second.installedDigest != null }.sortedWith(
        compareBy<Pair<ExtensionSource, SourceExtension>>(
            { (source, extension) -> source.selectionKey(extension) != activeKey },
            { (_, extension) -> !extension.needsAttention() },
            { (_, extension) -> extension.displayName.lowercase() },
        ),
    )
    val available = entries.filter { it.second.installedDigest == null }.sortedBy { it.second.displayName.lowercase() }
    if (uiState.actionFailed) ActionFailedBanner(event::clearActionFailure)
    if (all.any { it.second.installedDigest != null }) ExtensionOverviewCard(uiState, event)
    // The repositories right below the overview: they say where the extensions come from, and their + is easy to find.
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            PreferencesTitle(stringResource(if (all.isEmpty()) R.string.extension_sources_title else R.string.extension_sources_repositories))
        }
        IconButton(onClick = { showAdd = true }, enabled = uiState.trustAvailable && !uiState.isAdding,
            modifier = Modifier.padding(top = 16.dp, end = 16.dp).testTag("extension-source-add-open")) {
            Icon(painterResource(CoreR.drawable.add_24), contentDescription = stringResource(R.string.extension_sources_add))
        }
    }
    if (uiState.sources.isEmpty()) CenteredMessage(iconRes = CoreR.drawable.rss_feed_24,
        text = stringResource(R.string.extension_sources_empty), modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp))
    else uiState.sources.forEachIndexed { index, source ->
        ExtensionSourceCard(source, uiState.busySourceIds, uiState.trustAvailable, event,
            shape = preferenceShape(index, uiState.sources.size))
    }
    // The extensions with their own search under their heading: it filters this list and nothing above it.
    if (all.isNotEmpty()) {
        PreferencesTitle(stringResource(R.string.extension_manage_extensions_title))
        if (pinnedQuery == null && all.size > 1) ExtensionSearchField(ownQuery) { ownQuery = it }
    }
    if (active.isNotEmpty()) {
        SubsectionLabel(stringResource(R.string.extension_manage_active_title))
        ExtensionCards(active, uiState, event, activeKey)
    }
    if (available.isNotEmpty()) {
        SubsectionLabel(stringResource(R.string.extension_manage_available_title))
        ExtensionCards(available, uiState, event, activeKey)
    }
    if (query.isNotBlank() && entries.isEmpty()) Text(stringResource(R.string.extension_manage_no_results, query.trim()),
        modifier = Modifier.padding(24.dp).testTag("extensions-no-results"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
    if (showAdd) AlertDialog(onDismissRequest = { if (!uiState.isAdding) showAdd = false },
        modifier = Modifier.testTag("extension-source-add-dialog"),
        title = { Text(stringResource(R.string.extension_sources_add)) },
        text = { AddExtensionSourceForm(uiState, event) },
        confirmButton = { TextButton(onClick = event::addSource, enabled = uiState.url.isNotBlank() && !uiState.isAdding,
            modifier = Modifier.testTag("extension-source-add")) {
            Text(stringResource(if (uiState.isAdding) R.string.extension_sources_adding else R.string.extension_sources_add))
        } },
        dismissButton = { TextButton(onClick = { showAdd = false }, enabled = !uiState.isAdding) {
            Text(stringResource(R.string.extension_manage_cancel))
        } })
    uiState.trustPrompt?.let { UnverifiedSourceDialog(it, busy = uiState.isAdding,
        onConfirm = event::confirmTrust, onCancel = event::cancelTrust) }
}

/** A failed action as a quiet error card that a tap dismisses, instead of a loose text button. */
@Composable
private fun ActionFailedBanner(onDismiss: () -> Unit) {
    Surface(
        onClick = onDismiss,
        shape = singleShape,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("extension-action-failed"),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(CoreR.drawable.error_24), contentDescription = null)
            Text(stringResource(R.string.extension_sources_action_failed), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f))
        }
    }
}

/**
 * The state of the whole extension area at a glance: which source feeds the calendar, what waits for an update or a
 * look, when the repositories were asked last, and one button for every update.
 */
@Composable
private fun ExtensionOverviewCard(uiState: ExtensionSourcesUiState, event: ExtensionSourcesEvent) {
    val activeKey = uiState.productPolicy.activeReleaseSource
    val activeExtension = activeKey?.let { key -> uiState.sources.usableExtension(key) }
    val extensions = uiState.sources.filter { it.enabled }.flatMap { it.extensions }
    val updates = extensions.count { it.updateAvailable && it.activationAllowed }
    val attention = extensions.count { it.installedDigest != null && it.needsAttention() && !it.updateAvailable }
    val busy = uiState.hasSourceOperationInFlight()
    val checkedAt = uiState.sources.mapNotNull { it.lastAttemptAt }.maxOrNull()
    val now by produceState(java.time.Instant.now()) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            value = java.time.Instant.now()
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("extension-overview"),
        shape = singleShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.extension_overview_active_source), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            if (activeExtension != null) Text(
                listOfNotNull(activeExtension.displayName, activeExtension.installedVersion).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.testTag("extension-overview-active"),
            ) else Text(stringResource(R.string.extension_overview_no_active), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("extension-overview-active"))
            Text(
                text = when {
                    updates > 0 -> pluralStringResource(R.plurals.extension_overview_updates, updates, updates)
                    attention > 0 -> pluralStringResource(R.plurals.extension_overview_attention, attention, attention)
                    else -> stringResource(R.string.extension_overview_all_current)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (updates > 0 || attention > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = checkedAt?.let { at ->
                    val resolution = if (java.time.Duration.between(at, now) < java.time.Duration.ofMinutes(1))
                        android.text.format.DateUtils.SECOND_IN_MILLIS else android.text.format.DateUtils.MINUTE_IN_MILLIS
                    // Inside a sentence: Android writes "Vor 7 Minuten" for German, the sentence needs "vor 7 Minuten".
                    stringResource(R.string.extension_overview_checked,
                        android.text.format.DateUtils.getRelativeTimeSpanString(at.toEpochMilli(), now.toEpochMilli(), resolution)
                            .toString().replaceFirstChar { it.lowercase() })
                } ?: stringResource(R.string.extension_overview_never_checked),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            // A filled button: a tonal one has the color of this card and reads as plain text.
            if (updates > 0 && uiState.trustAvailable) Button(
                onClick = event::updateAll,
                enabled = !busy,
                modifier = Modifier.padding(top = 4.dp).testTag("extension-update-all"),
            ) {
                Icon(painterResource(CoreR.drawable.refresh_24), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.extension_update_all))
            }
        }
    }
}

/** Something the user should look at: an update, a failed update, a withdrawn or unusable package. */
internal fun SourceExtension.needsAttention(): Boolean =
    updateAvailable || revoked || lastUpdateFailure != null || (installedDigest != null && !installedUsable)

/** A lighter label inside a section, for its groups (installed, available). */
@Composable
private fun SubsectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 6.dp))
}

/** The extension search: one pill, always at the same place whatever the sources below it do. */
@Composable
fun ExtensionSearchField(query: String, onQueryChange: (String) -> Unit) {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        SearchPillField(value = query, onValueChange = { onQueryChange(it.take(256)) },
            placeholder = stringResource(R.string.extension_manage_search), modifier = Modifier.testTag("extensions-search"))
    }
}

@Composable
private fun ExtensionCards(
    entries: List<Pair<ExtensionSource, SourceExtension>>,
    uiState: ExtensionSourcesUiState,
    event: ExtensionSourcesEvent,
    activeKey: ExtensionSelectionKey?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        entries.forEachIndexed { index, (source, extension) ->
            val sourceBusy = source.id in uiState.busySourceIds || source.extensions.any { it.updateState.isInFlight() }
            // The rounded surfaceContainerHigh tile of the original settings rows and cards.
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp).testTag("extension-card"),
                shape = preferenceShape(index, entries.size),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    SourceExtensionInfo(
                        source = source,
                        extension = extension,
                        sourceBusy = sourceBusy,
                        diagnostics = source.selectionKey(extension)?.let { uiState.diagnostics[it] }.orEmpty(),
                        event = event,
                        isActiveSource = activeKey != null && source.selectionKey(extension) == activeKey,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddExtensionSourceForm(
    uiState: ExtensionSourcesUiState,
    event: ExtensionSourcesEvent,
) {
    Column {
        OutlinedTextField(
            value = uiState.url,
            onValueChange = event::onUrlChanged,
            modifier = Modifier.fillMaxWidth().testTag("extension-source-url"),
            label = { Text(stringResource(R.string.extension_sources_url)) },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { event.addSource() }),
        )
        uiState.addResult?.let { result ->
            val message = when (result) {
                is AddExtensionSourceResult.Added -> R.string.extension_sources_added
                is AddExtensionSourceResult.Duplicate -> R.string.extension_sources_duplicate
                AddExtensionSourceResult.InvalidUrl -> R.string.extension_sources_invalid_url
                AddExtensionSourceResult.LimitReached -> R.string.extension_sources_limit_reached
                AddExtensionSourceResult.PreviewFailed -> R.string.extension_sources_preview_failed
                // Shown as the decision dialog, never as a message line.
                is AddExtensionSourceResult.NeedsTrustConfirmation -> null
            }
            if (message != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }

    }
}

@Composable
private fun ExtensionSourceCard(
    source: ExtensionSource,
    busySourceIds: Set<String>,
    trustAvailable: Boolean,
    event: ExtensionSourcesEvent,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = singleShape,
) {
    val sourceBusy = source.id in busySourceIds || source.extensions.any { it.updateState.isInFlight() }
    var showRemoveConfirmation by remember(source.id) { mutableStateOf(false) }
    var menu by remember(source.id) { mutableStateOf(false) }
    var details by remember(source.id) { mutableStateOf(false) }
    Card(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 1.dp).testTag("extension-source-card"),
        shape = shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(CoreR.drawable.rss_feed_24), contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 16.dp))
            Column(Modifier.weight(1f)) {
                Text(repositoryDisplayName(source.url) ?: stringResource(R.string.extension_manage_unknown_repository),
                    style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.extension_sources_status, stringResource(
                    if (sourceBusy) R.string.extension_manage_working else sourceStatusString(source.status))),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("extension-source-status"))
                if (source.manuallyTrusted) Text(stringResource(R.string.extension_manage_manual_trust_short),
                    modifier = Modifier.testTag("extension-source-manual-trust"), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary)
                source.lastFailure?.let { Text(stringResource(R.string.extension_sources_last_failure, stringResource(sourceFailureString(it))),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("extension-source-menu")) {
                    Icon(painterResource(CoreR.drawable.more_vert_24), contentDescription = stringResource(R.string.extension_repository_actions))
                }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.extension_sources_refresh)) },
                        enabled = !sourceBusy && trustAvailable, modifier = Modifier.testTag("extension-source-refresh"),
                        onClick = { menu = false; event.refreshSource(source.id) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.extension_manage_details)) },
                        modifier = Modifier.testTag("extension-source-details"), onClick = { menu = false; details = true })
                    DropdownMenuItem(text = { Text(stringResource(R.string.extension_sources_remove)) }, enabled = !sourceBusy,
                        modifier = Modifier.testTag("extension-source-remove"), onClick = { menu = false; showRemoveConfirmation = true })
                }
            }
        }
    }
    if (details) AlertDialog(onDismissRequest = { details = false },
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(painterResource(CoreR.drawable.rss_feed_24), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(repositoryDisplayName(source.url) ?: stringResource(R.string.extension_manage_unknown_repository)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(source.url, style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.extension_sources_status, stringResource(sourceStatusString(source.status))),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (source.manuallyTrusted) Text(stringResource(R.string.extension_manage_manual_trust),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(source.id, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text(stringResource(R.string.extension_manage_close)) } })
    if (showRemoveConfirmation) {
        AlertDialog(
            onDismissRequest = { showRemoveConfirmation = false },
            title = { Text(stringResource(R.string.extension_manage_remove_source_title)) },
            text = { Text(stringResource(R.string.extension_manage_remove_source_message, source.id)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveConfirmation = false
                        event.removeSource(source.id)
                    },
                    enabled = !sourceBusy,
                    modifier = Modifier.testTag("extension-source-remove-confirm"),
                ) { Text(stringResource(R.string.extension_sources_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveConfirmation = false },
                    modifier = Modifier.testTag("extension-source-remove-cancel")) {
                    Text(stringResource(R.string.extension_manage_cancel))
                }
            },
        )
    }
}

@Composable
private fun SourceExtensionInfo(
    source: ExtensionSource,
    extension: SourceExtension,
    sourceBusy: Boolean,
    diagnostics: Map<String, String>,
    event: ExtensionSourcesEvent,
    isActiveSource: Boolean = false,
) {
    var dialog by remember(source.id, extension.extensionId) { mutableStateOf<ExtensionManageDialog?>(null) }
    // A confirmation belongs to this exact lifecycle snapshot. Any replacement or trust
    // change dismisses it instead of leaving an obsolete action on screen.
    var rollbackRequest by remember(source.id, extension.extensionId, extension.packageGeneration,
        extension.installedDigest, extension.rollbackTarget) { mutableStateOf<RollbackRequest?>(null) }
    val actionBusy = sourceBusy || extension.updateState.isInFlight()
    val updateStateLabel = stringResource(extensionUpdateStateLabel(extension.updateState))
    val installedStatusLabel = stringResource(installedPackageStatusLabel(extension))
    val unavailableLabel = stringResource(R.string.extension_manage_unavailable)
    val lastUpdateFailure = extension.lastUpdateFailure

    val repoTrust = diagnostics["Trust status"] ?: if (source.manuallyTrusted) stringResource(R.string.extension_manage_manual_trust) else null
    val primaryAction = when {
        source.enabled && !actionBusy && extension.activationAllowed && extension.installedDigest == null &&
            extension.installedStatus == com.axiel7.anihyou.release.core.source.InstalledPackageStatus.NOT_INSTALLED -> ExtensionPrimaryAction.INSTALL
        source.enabled && !actionBusy && extension.updateAvailable && extension.activationAllowed -> ExtensionPrimaryAction.UPDATE
        else -> null
    }
    fun askRollback() {
        val target = extension.rollbackTarget ?: return
        dialog = null
        rollbackRequest = RollbackRequest(source.id, extension.extensionId, extension.packageGeneration,
            extension.installedDigest, extension.installedVersion ?: unavailableLabel, target,
            extension.lastUpdateFailure?.let(::updateFailureLabel))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(40.dp).clearAndSetSemantics { }) {
            Box(contentAlignment = Alignment.Center) { Text(extension.displayName.take(1).uppercase(), style = MaterialTheme.typography.titleMedium) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(extension.displayName, style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (isActiveSource) StatePill(stringResource(R.string.extension_manage_active_badge),
                    MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary,
                    Modifier.testTag("extension-active-badge-${extension.extensionId}"))
            }
            Text(listOfNotNull(extension.installedVersion ?: extension.latestAvailableVersion,
                extensionTrackLabel(extension.supportedTracks)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val (pillContainer, pillContent) = updateStatePillColors(extension, actionBusy)
            StatePill(updateStateLabel, pillContainer, pillContent,
                Modifier.padding(top = 2.dp).testTag("extension-update-state-${extension.extensionId}").semantics {
                    liveRegion = LiveRegionMode.Polite; stateDescription = updateStateLabel
                })
            if (extension.revoked) Text(stringResource(R.string.extension_manage_state_revoked), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (!extension.installedUsable && extension.installedDigest != null) Text(installedStatusLabel,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (lastUpdateFailure != null) Text(stringResource(R.string.extension_manage_update_failure, stringResource(updateFailureLabel(lastUpdateFailure))),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("extension-update-failure-${extension.extensionId}"))
        }
        if (actionBusy) CircularProgressIndicator(Modifier.size(24.dp).testTag("extension-progress-${extension.extensionId}"), strokeWidth = 2.dp)
        else if (primaryAction != null) FilledTonalIconButton(onClick = { event.activate(source.id, extension.extensionId) },
            modifier = Modifier.testTag("extension-action-${extension.extensionId}")) {
            Icon(painterResource(if (primaryAction == ExtensionPrimaryAction.INSTALL) CoreR.drawable.arrow_downward_24 else CoreR.drawable.refresh_24),
                contentDescription = stringResource(if (primaryAction == ExtensionPrimaryAction.INSTALL) R.string.extension_install else R.string.extension_manage_update))
        }
        IconButton(onClick = { dialog = ExtensionManageDialog.CAPABILITIES },
            modifier = Modifier.testTag("extension-details-${extension.extensionId}")) {
            Icon(painterResource(CoreR.drawable.settings_24), contentDescription = stringResource(R.string.extension_manage_details_title, extension.displayName))
        }
    }
    if (extension.retryAvailable) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.extension_retry_held_back, extension.latestAvailableVersion ?: extension.version),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = { event.retry(source.id, extension.extensionId) }, enabled = source.enabled && !actionBusy,
                modifier = Modifier.testTag("extension-retry-${extension.extensionId}")) {
                Text(stringResource(R.string.extension_retry))
            }
        }
    } else if (!extension.activationAllowed && (extension.updateAvailable || extension.installedDigest == null))
        Text(stringResource(R.string.extension_sources_activation_unavailable), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
    if (dialog == ExtensionManageDialog.CAPABILITIES) {
        ExtensionCapabilityDialog(extension, repoTrust, actionBusy,
            onRemove = { dialog = ExtensionManageDialog.REMOVE_EXTENSION }, onRollback = ::askRollback, onDismiss = { dialog = null })
    } else if (dialog == ExtensionManageDialog.REMOVE_EXTENSION) {
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.extension_manage_remove_extension_title)) },
            text = { Text(stringResource(R.string.extension_manage_remove_extension_message, extension.displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        dialog = null
                        event.removeExtension(source.id, extension.extensionId)
                    },
                    enabled = !actionBusy,
                    modifier = Modifier.testTag("extension-remove-confirm-${extension.extensionId}"),
                ) { Text(stringResource(R.string.extension_sources_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null },
                    modifier = Modifier.testTag("extension-remove-cancel-${extension.extensionId}")) {
                    Text(stringResource(R.string.extension_manage_cancel))
                }
            },
        )
    }
    rollbackRequest?.let { request ->
        val rollbackTargetStillCurrent = extension.packageGeneration == request.expectedGeneration &&
            extension.installedDigest == request.currentDigest &&
            extension.rollbackTarget?.digest == request.target.digest &&
            extension.rollbackTarget?.trustState == request.target.trustState &&
            request.target.trustState == "TRUSTED"
        AlertDialog(
            onDismissRequest = { rollbackRequest = null },
            title = { Text(stringResource(R.string.extension_manage_rollback_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.extension_manage_rollback_versions,
                        request.currentVersion, request.target.version))
                    Text(stringResource(R.string.extension_manage_rollback_trust, request.target.trustState))
                    Text(stringResource(R.string.extension_manage_rollback_reason,
                        request.reason?.let { stringResource(it) } ?: stringResource(R.string.extension_manage_rollback_reason_default)))
                    Text(stringResource(R.string.extension_manage_rollback_warning))
                    if (!rollbackTargetStillCurrent) {
                        Text(stringResource(R.string.extension_manage_rollback_target_changed),
                            color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        rollbackRequest = null
                        event.rollback(request.sourceId, request.extensionId,
                            request.expectedGeneration, request.target.digest)
                    },
                    enabled = !actionBusy && rollbackTargetStillCurrent,
                    modifier = Modifier.testTag("extension-rollback-confirm-${extension.extensionId}"),
                ) { Text(stringResource(R.string.extension_manage_previous_good)) }
            },
            dismissButton = {
                TextButton(onClick = { rollbackRequest = null },
                    modifier = Modifier.testTag("extension-rollback-cancel-${extension.extensionId}")) {
                    Text(stringResource(R.string.extension_manage_cancel))
                }
            },
        )
    }
    if (extension.rollbackTarget == null && extension.installedDigest != null &&
        extension.updateState in setOf(ExtensionUpdateState.UPDATE_FAILED, ExtensionUpdateState.ROLLBACK_AVAILABLE)) {
        Text(stringResource(R.string.extension_manage_no_previous_good), style = MaterialTheme.typography.bodySmall)
    }
    if (!extension.metadataFresh) {
        Text(stringResource(R.string.extension_manage_metadata_stale), style = MaterialTheme.typography.bodySmall)
    }
    if (extension.candidateYanked) {
        // D1: when the withdrawn release is the one that is installed and healthy, it keeps running. Say that
        // instead of implying an error: only a withdrawn candidate that is not installed is a problem.
        val installedIsWithdrawn = extension.installedDigest != null && extension.installedDigest == extension.digest
        Text(stringResource(if (installedIsWithdrawn) R.string.extension_manage_installed_yanked
                else R.string.extension_manage_candidate_yanked),
            style = MaterialTheme.typography.bodySmall,
            color = if (installedIsWithdrawn) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("extension-yank-note-${extension.extensionId}"))
    }
}

/** A short state as a small colored pill. */
@Composable
private fun StatePill(text: String, container: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(8.dp), color = container, contentColor = content, modifier = modifier) {
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun updateStatePillColors(extension: SourceExtension, busy: Boolean) = when {
    extension.revoked || extension.lastUpdateFailure != null ||
        (extension.installedDigest != null && !extension.installedUsable) ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    busy -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    extension.updateAvailable -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
}

private enum class ExtensionPrimaryAction { INSTALL, UPDATE }
private enum class ExtensionManageDialog { CAPABILITIES, REMOVE_EXTENSION }

private data class RollbackRequest(
    val sourceId: String,
    val extensionId: String,
    val expectedGeneration: Long,
    val currentDigest: String?,
    val currentVersion: String,
    val target: com.axiel7.anihyou.release.core.source.ExtensionRollbackTarget,
    val reason: Int?,
)
