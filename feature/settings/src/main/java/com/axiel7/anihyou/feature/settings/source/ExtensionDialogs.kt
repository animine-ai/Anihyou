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
import com.axiel7.anihyou.release.core.source.ExtensionPreferences
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import com.axiel7.anihyou.release.core.source.ExtensionSource
import com.axiel7.anihyou.release.core.source.ExtensionSourceFailure
import com.axiel7.anihyou.release.core.source.ExtensionSourceStatus
import com.axiel7.anihyou.release.core.source.ExtensionUpdateFailure
import com.axiel7.anihyou.release.core.source.ExtensionUpdateState
import com.axiel7.anihyou.release.core.source.SourceExtension
import com.axiel7.anihyou.release.core.source.selectionKey

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionCapabilityDialog(extension: SourceExtension, repositoryTrust: String?, busy: Boolean,
    onRemove: () -> Unit, onRollback: () -> Unit, onDismiss: () -> Unit) {
    val releaseCapabilities = extension.capabilities.filter { it in setOf("CALENDAR", "RECENT", "DIRECT", "POSTPONEMENT") }
    val navigationCapabilities = extension.capabilities.filter { it in setOf("OVERVIEW_NAVIGATION", "EPISODE_NAVIGATION") }
    val otherCapabilities = extension.capabilities.filterNot { it in releaseCapabilities || it in navigationCapabilities }
    var technical by rememberSaveable { mutableStateOf(false) }
    val statusColor = if (extension.revoked || !extension.installedUsable && extension.installedDigest != null)
        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(52.dp).clearAndSetSemantics { }) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(extension.displayName.take(1).uppercase(), style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Column {
                    Text(extension.displayName, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        listOfNotNull(extension.installedVersion ?: extension.latestAvailableVersion,
                            if (extension.installedDigest != null) stringResource(installedPackageStatusLabel(extension)) else null)
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = statusColor,
                    )
                }
            }
        },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.extension_manage_installed_version, extension.installedVersion ?: stringResource(R.string.extension_manage_not_installed)),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("extension-installed-version-${extension.extensionId}"))
                        Text(stringResource(R.string.extension_manage_latest_authenticated_version, extension.latestAvailableVersion ?: stringResource(R.string.extension_manage_unavailable)),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("extension-latest-version-${extension.extensionId}"))
                        Text(stringResource(R.string.extension_manage_package_trust, stringResource(installedPackageStatusLabel(extension))),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("extension-installed-status-${extension.extensionId}"))
                    }
                }
                if (extension.installedDigest != null || extension.rollbackTarget != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (extension.rollbackTarget != null) OutlinedButton(onClick = onRollback, enabled = !busy,
                            modifier = Modifier.testTag("extension-rollback-${extension.extensionId}")) {
                            Text(stringResource(R.string.extension_manage_previous_good))
                        }
                        if (extension.installedDigest != null) OutlinedButton(onClick = onRemove, enabled = !busy,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.testTag("extension-remove-${extension.extensionId}")) {
                            Icon(painterResource(CoreR.drawable.delete_24), contentDescription = null,
                                modifier = Modifier.padding(end = 8.dp).size(18.dp))
                            Text(stringResource(R.string.extension_remove))
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.extension_manage_release_capabilities), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                    CapabilityChips(releaseCapabilities)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.extension_manage_navigation_capabilities), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                    CapabilityChips(navigationCapabilities)
                    Text(stringResource(R.string.extension_manage_authority_separation),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (otherCapabilities.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.extension_manage_other_capabilities), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                    CapabilityChips(otherCapabilities)
                }
                // Identity and package facts a user rarely needs: folded away until asked for.
                Column {
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { technical = !technical }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.extension_manage_technical_title), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        Icon(painterResource(if (technical) CoreR.drawable.expand_less_24 else CoreR.drawable.expand_more_24),
                            contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (technical) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.extension_manage_signed_id, extension.extensionId),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        extension.installedDigest?.let { installed ->
                            Text(stringResource(R.string.extension_manage_package_summary, extension.packageGeneration, installed.take(12)),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        repositoryTrust?.let { trust ->
                            Text(stringResource(R.string.extension_manage_authenticated_trust, trust),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("extension-details-close-${extension.extensionId}")) {
                Text(stringResource(R.string.extension_manage_close))
            }
        },
    )
}

/** The capabilities of an extension as quiet chips with readable names; an unknown one keeps its code. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CapabilityChips(capabilities: List<String>) {
    if (capabilities.isEmpty()) {
        Text(stringResource(R.string.extension_manage_none), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        capabilities.forEach { capability ->
            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(capabilityLabel(capability), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
            }
        }
    }
}

@Composable
private fun capabilityLabel(capability: String): String = when (capability) {
    "CALENDAR" -> stringResource(R.string.extension_capability_calendar)
    "RECENT" -> stringResource(R.string.extension_capability_recent)
    "DIRECT" -> stringResource(R.string.extension_capability_direct)
    "POSTPONEMENT" -> stringResource(R.string.extension_capability_postponement)
    "OVERVIEW_NAVIGATION" -> stringResource(R.string.extension_capability_overview)
    "EPISODE_NAVIGATION" -> stringResource(R.string.extension_capability_episodes)
    else -> capability
}


/**
 * Shown once for a source nothing could verify independently. It names what was actually received (URL, root fingerprint,
 * requested capabilities, hosts); the publisher names are the source's own claim. Confirming stores this acceptance only.
 */
@Composable
fun UnverifiedSourceDialog(
    preview: UnverifiedSourcePreview,
    busy: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        modifier = Modifier.testTag("extension-trust-dialog"),
        title = { Text(stringResource(R.string.extension_trust_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.extension_trust_warning), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.extension_trust_url, preview.url), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.extension_trust_repository, preview.repositoryId), style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.extension_trust_fingerprint, preview.rootFingerprint.chunked(8).joinToString(" ")),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    modifier = Modifier.testTag("extension-trust-fingerprint"),
                )
                Text(stringResource(R.string.extension_trust_capabilities, preview.capabilities.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.extension_trust_hosts, preview.hosts.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.extension_trust_publishers, preview.publisherIds.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy, modifier = Modifier.testTag("extension-trust-confirm")) {
                Text(stringResource(R.string.extension_trust_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = !busy, modifier = Modifier.testTag("extension-trust-cancel")) {
                Text(stringResource(R.string.extension_trust_cancel))
            }
        },
    )
}
