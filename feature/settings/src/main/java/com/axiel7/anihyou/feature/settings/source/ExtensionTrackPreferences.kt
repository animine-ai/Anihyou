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
import com.axiel7.anihyou.release.core.source.ExtensionFetchMode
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
internal fun ExtensionTrackPreferences(
    key: ExtensionSelectionKey,
    extension: SourceExtension,
    preferences: ExtensionPreferences,
    enabled: Boolean,
    canShowInProviderField: Boolean,
    event: ExtensionSourcesEvent,
    heading: String? = null,
) {
    val tracksByKind = extension.supportedTracks
        .filter(::isPreferenceTrack)
        .groupBy(::trackKind)
    val subTracks = tracksByKind[TrackKind.SUB].orEmpty()
    val dubTracks = tracksByKind[TrackKind.DUB].orEmpty()
    val languages = (subTracks + dubTracks)
        .map { it.substringBeforeLast('_').lowercase(java.util.Locale.ROOT) }
        .distinct()
        .sorted()

    if (subTracks.isNotEmpty() || dubTracks.isNotEmpty()) {
        PreferencesTitle(heading ?: stringResource(R.string.extension_sources_track_settings))
        if (subTracks.isNotEmpty()) {
            TrackSwitch(
                label = stringResource(R.string.extension_sources_sub_enabled),
                checked = subTracks.all { it in preferences.enabledTracks },
                enabled = enabled,
                testTag = "extension-preference-sub-${key.testTagPart()}",
                shape = preferenceShape(0, listOf(subTracks, dubTracks).count { it.isNotEmpty() }),
            ) { checked ->
                event.setPreferences(key, preferences.withTrackGroup(subTracks, checked))
            }
        }
        if (dubTracks.isNotEmpty()) {
            TrackSwitch(
                label = stringResource(R.string.extension_sources_dub_enabled),
                checked = dubTracks.all { it in preferences.enabledTracks },
                enabled = enabled,
                testTag = "extension-preference-dub-${key.testTagPart()}",
                shape = preferenceShape(if (subTracks.isEmpty()) 0 else 1, listOf(subTracks, dubTracks).count { it.isNotEmpty() }),
            ) { checked ->
                event.setPreferences(key, preferences.withTrackGroup(dubTracks, checked))
            }
        }
        if (subTracks.isNotEmpty() && dubTracks.isNotEmpty()) {
            PreferencesTitle(stringResource(R.string.extension_sources_track_priority))
            TrackPriorityOption(
                label = stringResource(R.string.extension_sources_sub_first),
                selected = preferences.priorityChoice(subTracks, dubTracks) == TrackPriority.SUB_FIRST,
                enabled = enabled,
                testTag = "extension-preference-priority-sub-first-${key.testTagPart()}",
                shape = preferenceShape(0, 4),
            ) {
                event.setPreferences(key, preferences.withPriority(subTracks, dubTracks, TrackPriority.SUB_FIRST))
            }
            TrackPriorityOption(
                label = stringResource(R.string.extension_sources_dub_first),
                selected = preferences.priorityChoice(subTracks, dubTracks) == TrackPriority.DUB_FIRST,
                enabled = enabled,
                testTag = "extension-preference-priority-dub-first-${key.testTagPart()}",
                shape = preferenceShape(1, 4),
            ) {
                event.setPreferences(key, preferences.withPriority(subTracks, dubTracks, TrackPriority.DUB_FIRST))
            }
            TrackPriorityOption(
                label = stringResource(R.string.extension_sources_sub_only),
                selected = preferences.priorityChoice(subTracks, dubTracks) == TrackPriority.SUB_ONLY,
                enabled = enabled,
                testTag = "extension-preference-priority-sub-only-${key.testTagPart()}",
                shape = preferenceShape(2, 4),
            ) {
                event.setPreferences(key, preferences.withPriority(subTracks, dubTracks, TrackPriority.SUB_ONLY))
            }
            TrackPriorityOption(
                label = stringResource(R.string.extension_sources_dub_only),
                selected = preferences.priorityChoice(subTracks, dubTracks) == TrackPriority.DUB_ONLY,
                enabled = enabled,
                testTag = "extension-preference-priority-dub-only-${key.testTagPart()}",
                shape = preferenceShape(3, 4),
            ) {
                event.setPreferences(key, preferences.withPriority(subTracks, dubTracks, TrackPriority.DUB_ONLY))
            }
        }
        if (languages.size > 1) {
            PreferencesTitle(stringResource(R.string.extension_sources_language_priority))
            languages.forEachIndexed { index, language ->
                SelectionOption(
                    label = stringResource(R.string.extension_sources_prefer_language, language.uppercase()),
                    selected = preferences.languageOrder.firstOrNull { it in languages } == language,
                    enabled = enabled,
                    onClick = {
                        val reorderedLanguages = listOf(language) +
                            preferences.languageOrder.filter { it != language } +
                            languages.filter { it != language && it !in preferences.languageOrder }
                        event.setPreferences(key, preferences.copy(languageOrder = reorderedLanguages.distinct()))
                    },
                    testTag = "extension-preference-language-$language-${key.testTagPart()}",
                    shape = preferenceShape(index, languages.size),
                )
            }
        }
    }

    ExtensionFetchPreferences(key, extension, preferences, enabled, event)

    if (canShowInProviderField) {
        TrackSwitch(
            label = stringResource(R.string.extension_sources_visible_in_provider_field),
            checked = preferences.visibleInProviderField,
            enabled = enabled,
            testTag = "extension-preference-provider-visible-${key.testTagPart()}",
        ) { checked ->
            event.setPreferences(key, preferences.copy(visibleInProviderField = checked))
        }
    }
}

/**
 * How this extension is asked: speed or stable, whether a manual refresh opens due episode pages, and which of its
 * sources are asked at all. None of these drops an answer that was asked for; they only decide what is asked and how fast.
 */
@Composable
private fun ExtensionFetchPreferences(
    key: ExtensionSelectionKey,
    extension: SourceExtension,
    preferences: ExtensionPreferences,
    enabled: Boolean,
    event: ExtensionSourcesEvent,
) {
    val listRoles = listOf("CALENDAR", "RECENT", "POSTPONEMENT").filter { it in extension.capabilities }
    val hasDirect = "DIRECT" in extension.capabilities
    if (listRoles.isEmpty() && !hasDirect) return
    val tag = key.testTagPart()
    PreferencesTitle(stringResource(R.string.extension_fetch_title))
    val rows = 1 + (if (hasDirect) 1 else 0) + listRoles.size
    var row = 0
    TrackSwitch(
        label = stringResource(R.string.extension_fetch_speed),
        summary = stringResource(R.string.extension_fetch_speed_summary),
        checked = preferences.fetchMode == ExtensionFetchMode.SPEED,
        enabled = enabled,
        testTag = "extension-preference-speed-$tag",
        shape = preferenceShape(row++, rows),
    ) { checked ->
        event.setPreferences(key, preferences.copy(
            fetchMode = if (checked) ExtensionFetchMode.SPEED else ExtensionFetchMode.STABLE))
    }
    if (hasDirect) TrackSwitch(
        label = stringResource(R.string.extension_fetch_direct),
        summary = stringResource(R.string.extension_fetch_direct_summary),
        checked = preferences.directChecks,
        enabled = enabled,
        testTag = "extension-preference-direct-$tag",
        shape = preferenceShape(row++, rows),
    ) { checked -> event.setPreferences(key, preferences.copy(directChecks = checked)) }
    val activeLists = listRoles.filter { it !in preferences.disabledRoles }
    listRoles.forEach { role ->
        val on = role !in preferences.disabledRoles
        TrackSwitch(
            label = stringResource(when (role) {
                "CALENDAR" -> R.string.extension_fetch_role_calendar
                "RECENT" -> R.string.extension_fetch_role_recent
                else -> R.string.extension_fetch_role_postponement
            }),
            checked = on,
            // The last source that is still asked cannot be switched off here; switching the extension off does that.
            enabled = enabled && !(on && activeLists.size == 1),
            testTag = "extension-preference-role-${role.lowercase(java.util.Locale.ROOT)}-$tag",
            shape = preferenceShape(row++, rows),
        ) { checked ->
            event.setPreferences(key, preferences.copy(
                disabledRoles = if (checked) preferences.disabledRoles - role else preferences.disabledRoles + role))
        }
    }
}

@Composable
internal fun SelectionOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    shape: RoundedCornerShape = singleShape,
) {
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 1.dp)) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .testTag(testTag)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
        )
        Spacer(Modifier.size(12.dp))
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}
}

@Composable
private fun TrackPriorityOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    shape: RoundedCornerShape = singleShape,
    onClick: () -> Unit,
) {
    SelectionOption(
        label = label,
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        testTag = testTag,
        shape = shape,
    )
}

@Composable
internal fun TrackSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    shape: RoundedCornerShape = singleShape,
    summary: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 1.dp)) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (summary != null) Text(summary, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.testTag(testTag),
        )
    }
}
}

private enum class TrackKind { SUB, DUB, OTHER }
private enum class TrackPriority { SUB_FIRST, DUB_FIRST, SUB_ONLY, DUB_ONLY, NONE }

private fun trackKind(track: String): TrackKind = when {
    track.endsWith("_SUB", ignoreCase = true) -> TrackKind.SUB
    track.endsWith("_DUB", ignoreCase = true) -> TrackKind.DUB
    else -> TrackKind.OTHER
}

private fun isPreferenceTrack(track: String): Boolean =
    track != "UNKNOWN" && track.matches(Regex("[A-Za-z0-9_-]+")) &&
        trackKind(track) != TrackKind.OTHER && track.substringBeforeLast('_').isNotBlank()

internal fun SourceExtension.isUsableInstalled(): Boolean =
    installedDigest != null && installedUsable

internal fun SourceExtension.supportsNavigation(): Boolean =
    capabilities.any { it == "OVERVIEW_NAVIGATION" || it == "EPISODE_NAVIGATION" }

internal fun ExtensionSelectionKey.testTagPart(): String =
    listOf(sourceId, extensionId, publisherId, providerId).joinToString("-")

internal fun ExtensionPreferences.withGenericDefaults(extension: SourceExtension): ExtensionPreferences {
    return ExtensionPreferences.forTracks(extension.supportedTracks).copy(visibleInProviderField = visibleInProviderField)
}

private fun ExtensionPreferences.withTrackGroup(tracks: List<String>, enabled: Boolean): ExtensionPreferences {
    val updatedEnabled = if (enabled) enabledTracks + tracks else enabledTracks - tracks.toSet()
    val updatedOrder = (preferredTrackOrder + tracks).distinct()
    return copy(enabledTracks = updatedEnabled, preferredTrackOrder = updatedOrder)
}

private fun ExtensionPreferences.withPriority(
    subTracks: List<String>,
    dubTracks: List<String>,
    priority: TrackPriority,
): ExtensionPreferences {
    val supportedGroups = subTracks.toSet() + dubTracks.toSet()
    val orderedTracks = when (priority) {
        TrackPriority.SUB_FIRST -> subTracks + dubTracks
        TrackPriority.DUB_FIRST -> dubTracks + subTracks
        TrackPriority.SUB_ONLY -> subTracks
        TrackPriority.DUB_ONLY -> dubTracks
        TrackPriority.NONE -> preferredTrackOrder
    }
    val enabled = when (priority) {
        TrackPriority.SUB_FIRST, TrackPriority.DUB_FIRST -> enabledTracks + supportedGroups
        TrackPriority.SUB_ONLY -> (enabledTracks - dubTracks.toSet()) + subTracks
        TrackPriority.DUB_ONLY -> (enabledTracks - subTracks.toSet()) + dubTracks
        TrackPriority.NONE -> enabledTracks
    }
    val nextOrder = (orderedTracks + preferredTrackOrder.filterNot { it in supportedGroups }).distinct()
    return copy(enabledTracks = enabled, preferredTrackOrder = nextOrder)
}

private fun ExtensionPreferences.priorityChoice(subTracks: List<String>, dubTracks: List<String>): TrackPriority {
    val subEnabled = subTracks.any { it in enabledTracks }
    val dubEnabled = dubTracks.any { it in enabledTracks }
    if (subEnabled && !dubEnabled) return TrackPriority.SUB_ONLY
    if (!subEnabled && dubEnabled) return TrackPriority.DUB_ONLY
    if (!subEnabled && !dubEnabled) return TrackPriority.NONE
    val order = preferredTrackOrder.filter { it in enabledTracks && (it in subTracks || it in dubTracks) }
    val first = order.firstOrNull() ?: return TrackPriority.NONE
    return if (first in subTracks) TrackPriority.SUB_FIRST else TrackPriority.DUB_FIRST
}
