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

internal fun ExtensionUpdateState.isInFlight(): Boolean = when (this) {
    ExtensionUpdateState.CHECKING,
    ExtensionUpdateState.DOWNLOADING,
    ExtensionUpdateState.VERIFYING,
    ExtensionUpdateState.STAGING,
    ExtensionUpdateState.ACTIVATING,
    ExtensionUpdateState.ROLLING_BACK -> true
    else -> false
}

internal fun extensionUpdateStateLabel(state: ExtensionUpdateState): Int = when (state) {
    ExtensionUpdateState.NOT_INSTALLED -> R.string.extension_manage_state_not_installed
    ExtensionUpdateState.INSTALLED_CURRENT -> R.string.extension_manage_state_current
    ExtensionUpdateState.UPDATE_AVAILABLE -> R.string.extension_manage_state_update_available
    ExtensionUpdateState.CHECKING -> R.string.extension_manage_state_checking
    ExtensionUpdateState.DOWNLOADING -> R.string.extension_manage_state_downloading
    ExtensionUpdateState.VERIFYING -> R.string.extension_manage_state_verifying
    ExtensionUpdateState.STAGING -> R.string.extension_manage_state_staging
    ExtensionUpdateState.ACTIVATING -> R.string.extension_manage_state_activating
    ExtensionUpdateState.UPDATED -> R.string.extension_manage_state_updated
    ExtensionUpdateState.UPDATE_FAILED -> R.string.extension_manage_state_update_failed
    ExtensionUpdateState.ROLLBACK_AVAILABLE -> R.string.extension_manage_state_previous_good_available
    ExtensionUpdateState.ROLLING_BACK -> R.string.extension_manage_state_rolling_back
    ExtensionUpdateState.ROLLED_BACK -> R.string.extension_manage_state_rolled_back
    ExtensionUpdateState.REVOKED -> R.string.extension_manage_state_revoked
    ExtensionUpdateState.QUARANTINED -> R.string.extension_manage_state_quarantined
    ExtensionUpdateState.UNUSABLE -> R.string.extension_manage_state_unusable
    ExtensionUpdateState.TRUST_UNAVAILABLE -> R.string.extension_manage_state_trust_unavailable
}

internal fun installedPackageStatusLabel(extension: SourceExtension): Int =
    when (extension.installedStatus) {
        com.axiel7.anihyou.release.core.source.InstalledPackageStatus.NOT_INSTALLED -> R.string.extension_manage_trust_not_installed
        com.axiel7.anihyou.release.core.source.InstalledPackageStatus.USABLE -> R.string.extension_manage_trust_usable
        com.axiel7.anihyou.release.core.source.InstalledPackageStatus.REVOKED -> R.string.extension_manage_trust_revoked
        com.axiel7.anihyou.release.core.source.InstalledPackageStatus.QUARANTINED -> R.string.extension_manage_trust_quarantined
        com.axiel7.anihyou.release.core.source.InstalledPackageStatus.UNUSABLE -> R.string.extension_manage_trust_unusable
        com.axiel7.anihyou.release.core.source.InstalledPackageStatus.TRUST_UNAVAILABLE -> R.string.extension_manage_trust_unavailable
    }

internal fun updateFailureLabel(failure: ExtensionUpdateFailure): Int = when (failure) {
    ExtensionUpdateFailure.NETWORK -> R.string.extension_manage_failure_network
    ExtensionUpdateFailure.TRUST -> R.string.extension_manage_failure_trust
    ExtensionUpdateFailure.METADATA -> R.string.extension_manage_failure_metadata
    ExtensionUpdateFailure.SIGNATURE_OR_BINDING -> R.string.extension_manage_failure_signature
    ExtensionUpdateFailure.DIGEST -> R.string.extension_manage_failure_digest
    ExtensionUpdateFailure.RUNTIME -> R.string.extension_manage_failure_runtime
    ExtensionUpdateFailure.SMOKE -> R.string.extension_manage_failure_smoke
    ExtensionUpdateFailure.ACTIVATION -> R.string.extension_manage_failure_activation
    ExtensionUpdateFailure.STORAGE -> R.string.extension_manage_failure_storage
    ExtensionUpdateFailure.CANCELLED -> R.string.extension_manage_failure_cancelled
    ExtensionUpdateFailure.INTERRUPTED -> R.string.extension_manage_failure_interrupted
}

internal fun repositoryHost(url: String): String? = try {
    java.net.URI(url).host?.takeIf { it.isNotBlank() }
} catch (_: Exception) {
    null
}

@Composable
internal fun extensionTrackLabel(tracks: Set<String>): String? = when (tracks) {
    setOf("DE_SUB", "DE_DUB") -> stringResource(R.string.extension_manage_tracks_german)
    setOf("DE_SUB") -> stringResource(R.string.extension_manage_tracks_german_sub)
    setOf("DE_DUB") -> stringResource(R.string.extension_manage_tracks_german_dub)
    else -> tracks.filter { it != "UNKNOWN" }.sorted().joinToString(" / ").takeIf { it.isNotBlank() }
}


internal fun sourceStatusString(status: ExtensionSourceStatus): Int = when (status) {
    ExtensionSourceStatus.ADDED -> R.string.extension_sources_status_added
    ExtensionSourceStatus.DISABLED -> R.string.extension_sources_status_disabled
    ExtensionSourceStatus.TRUST_UNAVAILABLE -> R.string.extension_sources_status_trust_unavailable
    ExtensionSourceStatus.CURRENT -> R.string.extension_sources_status_current
    ExtensionSourceStatus.UPDATE_AVAILABLE -> R.string.extension_sources_status_update_available_label
    ExtensionSourceStatus.ERROR -> R.string.extension_sources_status_error
    ExtensionSourceStatus.REVOKED -> R.string.extension_sources_status_revoked
}

internal fun sourceFailureString(failure: ExtensionSourceFailure): Int = when (failure) {
    ExtensionSourceFailure.AUTHENTICATION_UNAVAILABLE -> R.string.extension_sources_failure_authentication
    ExtensionSourceFailure.NETWORK -> R.string.extension_sources_failure_network
    ExtensionSourceFailure.INVALID_METADATA -> R.string.extension_sources_failure_metadata
    ExtensionSourceFailure.INVALID_PACKAGE -> R.string.extension_sources_failure_package
    ExtensionSourceFailure.UNSUPPORTED_RUNTIME -> R.string.extension_sources_failure_runtime
    ExtensionSourceFailure.STORAGE -> R.string.extension_sources_failure_storage
}
