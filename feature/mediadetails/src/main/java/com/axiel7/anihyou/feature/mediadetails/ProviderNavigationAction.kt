package com.axiel7.anihyou.feature.mediadetails

import androidx.compose.runtime.Immutable
import com.axiel7.anihyou.release.core.navigation.SeriesCandidate
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey

/** A navigation the user started: the series page of one provider, or the next unwatched episode. */
sealed interface ProviderNavigationAction {
    data class Overview(val key: ExtensionSelectionKey) : ProviderNavigationAction
    data object WatchNext : ProviderNavigationAction
}

/** Several provider series may be this title; the user picks one, which is kept, and [action] runs again. */
@Immutable
data class ProviderSeriesChoice(
    val action: ProviderNavigationAction,
    val providerKey: ExtensionSelectionKey,
    val providerName: String,
    val candidates: List<SeriesCandidate>,
)
