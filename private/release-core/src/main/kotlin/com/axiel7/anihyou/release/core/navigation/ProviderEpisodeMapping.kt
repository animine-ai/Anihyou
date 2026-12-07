package com.axiel7.anihyou.release.core.navigation

import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Host-validated segment; no implicit season/cour offset or website URL. */
data class ProviderEpisodeSegment(
    val key: ExtensionSelectionKey,
    val mediaId: Int,
    val seriesKey: String,
    val sourceSeason: Int,
    val providerFirst: Int,
    val canonicalFirst: Int,
    val count: Int,
) {
    init {
        require(mediaId > 0 && seriesKey.length in 1..128 && sourceSeason in 1..9999)
        require(providerFirst in 1..9999 && canonicalFirst in 1..9999 && count in 1..9999)
        require(providerFirst + count - 1 <= 9999 && canonicalFirst + count - 1 <= 9999)
    }
    fun providerEpisode(canonical: BigDecimal): BigDecimal? = map(canonical, canonicalFirst, providerFirst)
    fun canonicalEpisode(provider: BigDecimal): BigDecimal? = map(provider, providerFirst, canonicalFirst)
    private fun map(number: BigDecimal, first: Int, destination: Int): BigDecimal? {
        if (number < BigDecimal(first) || number >= BigDecimal(first + count)) return null
        return number - BigDecimal(first) + BigDecimal(destination)
    }
}

object ProviderEpisodeMapper {
    fun coordinate(segments: List<ProviderEpisodeSegment>, key: ExtensionSelectionKey, mediaId: Int,
        number: BigDecimal, availableTracks: Set<String>): ProviderCoordinate? {
        val segment = segments.filter { it.key == key && it.mediaId == mediaId && it.providerEpisode(number) != null }
            .singleOrNull() ?: return null
        return ProviderCoordinate(key, mediaId, number, segment.seriesKey, segment.sourceSeason,
            segment.providerEpisode(number)!!.stripTrailingZeros().toPlainString(), availableTracks)
    }
}

data class ProviderNavigationProductState(
    val providers: List<NavigationProvider> = emptyList(),
    val watchNext: WatchNextState = WatchNextState.Unavailable(NavigationUnavailableReason.NO_ACTIVE_SOURCE),
    val watchTarget: ValidatedNavigationTarget? = null,
    val loading: Boolean = false,
    val failure: NavigationUnavailableReason? = null,
    val mappingProviders: List<NavigationProvider> = emptyList(),
    val activeReleaseSource: ExtensionSelectionKey? = null,
    /** Released unwatched episodes, independent of available navigation links. Null means unknown. */
    val backlog: WatchBacklog? = null,
) {
    val watchNextCount: Int get() = backlog?.count ?: if (backlog == null)
        (watchNext as? WatchNextState.Candidate)?.behindCount ?: 0 else 0
}

interface ProviderNavigationProductRepository {
    fun observe(mediaId: Int, watchedProgress: Int): Flow<ProviderNavigationProductState>
    fun observe(mediaId: Int, watchedProgress: Int, basis: AniListReleaseBasis?): Flow<ProviderNavigationProductState> =
        observe(mediaId, watchedProgress)
    suspend fun overview(mediaId: Int, key: ExtensionSelectionKey): ProviderNavigationResult
    suspend fun watchNext(mediaId: Int, watchedProgress: Int): ProviderNavigationResult
    suspend fun watchNext(mediaId: Int, watchedProgress: Int, basis: AniListReleaseBasis?): ProviderNavigationResult =
        watchNext(mediaId, watchedProgress)
    suspend fun preferProvider(key: ExtensionSelectionKey)
    suspend fun launch(target: ValidatedNavigationTarget): ProviderNavigationResult
    suspend fun setEpisodeMapping(segment: ProviderEpisodeSegment)

    /** Like [overview], but finds the series in the provider's full list when no mapping names it. */
    suspend fun overview(mediaId: Int, key: ExtensionSelectionKey, hint: NavigationMediaHint?): ProviderNavigationResult =
        overview(mediaId, key)
    /** Like [watchNext], but finds series, season and episode from the provider's pages when no mapping names them. */
    suspend fun watchNext(mediaId: Int, watchedProgress: Int, basis: AniListReleaseBasis?,
        hint: NavigationMediaHint?): ProviderNavigationResult = watchNext(mediaId, watchedProgress, basis)
    /** Keeps the series the user picked from [ProviderNavigationResult.ChooseSeries] for this title. */
    suspend fun chooseSeries(mediaId: Int, key: ExtensionSelectionKey, seriesKey: String) = Unit
    /** Loads the provider's full list again now, if the last attempt is at least four hours old. */
    suspend fun refreshCatalog(key: ExtensionSelectionKey): CatalogRefreshResult = CatalogRefreshResult.UNSUPPORTED
    /** Loads every provider's full list that is due under the automatic (monthly, next day after a failure) policy. */
    suspend fun refreshDueCatalogs() = Unit
}

enum class CatalogRefreshResult { REFRESHED, TOO_SOON, FAILED, UNSUPPORTED }

object EmptyProviderNavigationProductRepository : ProviderNavigationProductRepository {
    override fun observe(mediaId: Int, watchedProgress: Int) = flowOf(ProviderNavigationProductState())
    override suspend fun overview(mediaId: Int, key: ExtensionSelectionKey) = unavailable()
    override suspend fun watchNext(mediaId: Int, watchedProgress: Int) = unavailable()
    override suspend fun preferProvider(key: ExtensionSelectionKey) = Unit
    override suspend fun launch(target: ValidatedNavigationTarget) = unavailable()
    override suspend fun setEpisodeMapping(segment: ProviderEpisodeSegment) = Unit
    private fun unavailable() = ProviderNavigationResult.Unavailable(NavigationUnavailableReason.NO_PROVIDERS)
}
