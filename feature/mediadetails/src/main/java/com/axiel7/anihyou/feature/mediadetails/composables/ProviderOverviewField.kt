package com.axiel7.anihyou.feature.mediadetails.composables

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.axiel7.anihyou.feature.mediadetails.ProviderSeriesChoice
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.axiel7.anihyou.core.resources.R
import com.axiel7.anihyou.release.core.extension.NavigationCapability
import com.axiel7.anihyou.release.core.navigation.NavigationUnavailableReason
import com.axiel7.anihyou.release.core.navigation.ProviderNavigationProductState
import com.axiel7.anihyou.release.core.navigation.WatchNextState
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey

/**
 * The installed providers' chips. A chip opens the provider's series page; while it resolves, the chip itself shows the
 * progress and the other chips wait. Failures appear as a dialog ([ProviderNavigationDialogs]), never as text below.
 */
@VisibleForTesting
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProviderOverviewField(
    navigationState: ProviderNavigationProductState,
    onOpenProvider: (ExtensionSelectionKey) -> Unit,
    onChooseProvider: (ExtensionSelectionKey) -> Unit,
    modifier: Modifier = Modifier,
    pendingProvider: ExtensionSelectionKey? = null,
    busy: Boolean = pendingProvider != null,
    streamingLinks: @Composable () -> Unit = {},
) {
    var showProviderChooser by remember { mutableStateOf(false) }
    val overviewProviders = navigationState.providers.filter {
        NavigationCapability.OVERVIEW_NAVIGATION in it.capabilities
    }.distinctBy { it.key }.sortedBy { if (it.key == navigationState.activeReleaseSource) 0 else 1 }
    val chooserProviders = (navigationState.watchNext as? WatchNextState.ChooseProvider)
        ?.providers.orEmpty()

    if (showProviderChooser && chooserProviders.size > 1) {
        AlertDialog(
            modifier = Modifier.testTag("provider-watch-next-chooser-dialog"),
            onDismissRequest = { showProviderChooser = false },
            title = { Text(stringResource(R.string.choose_watch_next_provider)) },
            text = {
                Column {
                    chooserProviders.forEach { provider ->
                        TextButton(
                            onClick = {
                                showProviderChooser = false
                                onChooseProvider(provider.key)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                        ) {
                            Text(provider.displayName, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showProviderChooser = false }) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }

    Column(modifier = modifier.testTag("provider-overview-field")) {
        FlowRow(
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
        ) {
            overviewProviders.forEachIndexed { index, provider ->
                val pending = provider.key == pendingProvider
                AssistChip(
                    onClick = { if (!busy) onOpenProvider(provider.key) },
                    enabled = pending || !busy,
                    label = { Text(provider.displayName) },
                    leadingIcon = if (pending) {
                        {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(AssistChipDefaults.IconSize)
                                    .testTag("provider-overview-loading-$index"),
                                strokeWidth = 2.dp,
                            )
                        }
                    } else null,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .semantics { if (pending) stateDescription = "loading" }
                        .testTag("provider-overview-$index"),
                )
            }
            streamingLinks()
        }

        if (chooserProviders.size > 1) {
            TextButton(
                onClick = { showProviderChooser = true },
                enabled = !busy,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .testTag("provider-watch-next-chooser"),
            ) {
                Text(stringResource(R.string.choose_watch_next_provider))
            }
        }
    }
}

/** Why a navigation the user started failed, and the series choice when the provider's list names several. */
@VisibleForTesting
@Composable
fun ProviderNavigationDialogs(
    error: NavigationUnavailableReason?,
    errorProviderName: String?,
    seriesChoice: ProviderSeriesChoice?,
    onDismissError: () -> Unit,
    onChooseSeries: (String) -> Unit,
    onDismissSeriesChoice: () -> Unit,
) {
    if (error != null) {
        AlertDialog(
            modifier = Modifier.testTag("provider-navigation-error-dialog"),
            onDismissRequest = onDismissError,
            title = {
                Text(
                    if (errorProviderName != null) stringResource(R.string.navigation_error_title, errorProviderName)
                    else stringResource(R.string.navigation_error_title_generic)
                )
            },
            text = { Text(error.localizedNavigationMessage()) },
            confirmButton = {
                TextButton(onClick = onDismissError) { Text(stringResource(R.string.ok)) }
            },
        )
    }
    if (seriesChoice != null) {
        AlertDialog(
            modifier = Modifier.testTag("provider-series-choice-dialog"),
            onDismissRequest = onDismissSeriesChoice,
            title = { Text(stringResource(R.string.choose_series_title, seriesChoice.providerName)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.choose_series_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    seriesChoice.candidates.forEachIndexed { index, candidate ->
                        ListItem(
                            headlineContent = { Text(candidate.title) },
                            supportingContent = { Text(candidate.seriesKey, style = MaterialTheme.typography.bodySmall) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onChooseSeries(candidate.seriesKey) }
                                .testTag("provider-series-choice-$index"),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismissSeriesChoice) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun NavigationUnavailableReason.localizedNavigationMessage(): String = stringResource(
    when (this) {
        NavigationUnavailableReason.NO_ACTIVE_SOURCE -> R.string.navigation_no_active_source
        NavigationUnavailableReason.RELEASE_SOURCE_UNAVAILABLE -> R.string.navigation_release_source_unavailable
        NavigationUnavailableReason.NO_PROVIDERS,
        NavigationUnavailableReason.PROVIDER_UNAVAILABLE -> R.string.navigation_provider_unavailable
        NavigationUnavailableReason.CHOOSE_PROVIDER -> R.string.navigation_choose_provider
        NavigationUnavailableReason.UNKNOWN_PROGRESS -> R.string.navigation_unknown_progress
        NavigationUnavailableReason.NO_RELEASED_UNWATCHED -> R.string.navigation_no_released_episode
        NavigationUnavailableReason.MISSING_MAPPING -> R.string.navigation_missing_mapping
        NavigationUnavailableReason.TRACK_UNAVAILABLE -> R.string.navigation_track_unavailable
        NavigationUnavailableReason.INVALID_TARGET -> R.string.navigation_invalid_target
        NavigationUnavailableReason.STALE_RESULT -> R.string.navigation_stale_result
        NavigationUnavailableReason.LAUNCH_FAILED -> R.string.navigation_launch_failed
        NavigationUnavailableReason.NOT_IN_CATALOG -> R.string.navigation_not_in_catalog
        NavigationUnavailableReason.CATALOG_UNAVAILABLE -> R.string.navigation_catalog_unavailable
    }
)
