package com.axiel7.anihyou.release.data.extension

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.axiel7.anihyou.release.core.log.AppLog
import com.axiel7.anihyou.release.core.extension.*
import com.axiel7.anihyou.release.core.navigation.*
import com.axiel7.anihyou.release.core.source.*
import com.axiel7.anihyou.release.core.model.ReleasePhase
import com.axiel7.anihyou.release.core.model.ReleaseAuthority
import com.axiel7.anihyou.release.data.db.ReleaseDatabase
import com.axiel7.anihyou.release.data.repository.RoomReleaseReconciliationRepository
import java.io.File
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext

class InstalledProviderNavigationGateway(
    private val sources: ExtensionSourceRepository,
    private val installed: InstalledExtensionAccess,
    private val runtime: ExtensionRuntime,
    private val networkDirectory: File,
) : ProviderNavigationGateway {
    override suspend fun providers(): List<NavigationProvider> = buildList {
        for (source in sources.sources.value) for (entry in source.extensions) {
            val key = source.selectionKey(entry) ?: continue
            val packageValue = installed.loadInstalled(key) ?: continue
            if (packageValue.navigationCapabilities.isEmpty()) continue
            add(NavigationProvider(key, packageValue.displayName, packageValue.packageDigest,
                packageValue.navigationCapabilities, packageValue.grantedHosts, entry.supportedTracks,
                packageValue.packageGeneration))
        }
    }

    override suspend fun dispatch(provider: NavigationProvider, request: NavigationContextV1, generation: String): ProviderNavigationTargetV1? =
        dispatcher(provider).navigate(request, generation)

    override suspend fun catalog(provider: NavigationProvider): List<CatalogEntryV1>? = try {
        dispatcher(provider).catalog(context(provider, NavigationTargetKind.CATALOG,
            NavigationWireCodecV1.CATALOG_KEY, null), "catalog-${java.util.UUID.randomUUID()}")
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) {
        AppLog.w("navigation") { "catalog failed for ${provider.key.providerId}: ${error.message ?: error.javaClass.simpleName}" }
        null
    }

    override suspend fun season(provider: NavigationProvider, seriesKey: String, season: Int?): NavigationSeasonOutputV1? = try {
        dispatcher(provider).season(context(provider, NavigationTargetKind.SEASON, seriesKey, season),
            "season-${java.util.UUID.randomUUID()}")
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) {
        AppLog.w("navigation") { "season failed for ${provider.key.providerId}/$seriesKey: ${error.message ?: error.javaClass.simpleName}" }
        null
    }

    private fun context(provider: NavigationProvider, kind: NavigationTargetKind, seriesKey: String, season: Int?) =
        NavigationContextV1(1, ExtensionId.parse(provider.key.extensionId), ProviderId.parse(provider.key.providerId),
            java.time.Instant.now().toString(), kind, "navigation-${java.util.UUID.randomUUID().toString().take(8)}",
            seriesKey, null, season, null, null)

    private fun dispatcher(provider: NavigationProvider): ProductionNavigationDispatcher {
        val repository = object : VerifiedExtensionRepository {
            override suspend fun loadUsable(providerId: ProviderId): VerifiedExtensionPackage? =
                if (providerId.value != provider.key.providerId) null else installed.loadInstalled(provider.key)
                    ?.takeIf { it.packageDigest == provider.packageDigest && it.packageGeneration == provider.packageGeneration }
        }
        return ProductionExtensionDispatches.create(repository, runtime, networkDirectory,
            ExtensionObservationPolicy { _, _ -> false }).navigation
    }

    override suspend fun <T> withCurrentProvider(provider: NavigationProvider, block: suspend () -> T): T? =
        installed.withCurrentGeneration(provider.key, provider.packageDigest, provider.packageGeneration) {
            if (providers().singleOrNull { it.key == provider.key } == provider) block() else null
        }
}

class AndroidExternalNavigationLauncher(context: Context) : ExternalNavigationLauncher {
    private val context = context.applicationContext
    override suspend fun launch(target: ValidatedNavigationTarget): Boolean = withContext(Dispatchers.Main.immediate) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: android.content.ActivityNotFoundException) { false }
        catch (_: SecurityException) { false }
    }
}

class ExtensionProviderNavigationProductRepository(
    private val sources: ExtensionSourceRepository,
    private val policy: ExtensionProductPolicyRepository,
    private val gateway: ProviderNavigationGateway,
    private val store: FileProviderNavigationStateStore,
    private val database: ReleaseDatabase,
    private val reconciliation: RoomReleaseReconciliationRepository,
    private val launcher: ExternalNavigationLauncher,
    /** The provider's full series list; null keeps navigation to the series the release data already names. */
    private val catalog: ProviderSeriesCatalog? = null,
) : ProviderNavigationProductRepository {
    private val coordinator = ProviderNavigationCoordinator(gateway, policy)
    private val resolver = WatchNextResolver()
    private data class TargetCacheKey(val generation: Long, val provider: NavigationProvider,
        val coordinate: ProviderCoordinate, val kind: NavigationTargetKind)
    private data class CachedTarget(val result: ProviderNavigationResult.Ready, val expiresAtNanos: Long)
    private val targetCache = LinkedHashMap<TargetCacheKey, CachedTarget>(512, 0.75f, true)

    /** Short-lived positive receipts avoid redispatching unchanged Room emissions and the chosen target. */
    private suspend fun resolveTarget(coordinate: ProviderCoordinate, kind: NavigationTargetKind,
        provider: NavigationProvider): ProviderNavigationResult {
        val snapshot = policy.policy.value
        val key = TargetCacheKey(snapshot.generation, provider, coordinate, kind)
        synchronized(targetCache) { targetCache[key]?.takeIf { it.expiresAtNanos > System.nanoTime() } }
            ?.let { return it.result }
        val result = coordinator.resolve(coordinate, kind)
        if (result is ProviderNavigationResult.Ready && policy.policy.value == snapshot) synchronized(targetCache) {
            targetCache[key] = CachedTarget(result, System.nanoTime() + 30_000_000_000L)
            while (targetCache.size > 512) targetCache.remove(targetCache.keys.first())
        }
        store.recordNavigation(provider.key, provider.packageDigest,
            if (result is ProviderNavigationResult.Ready) "READY" else "UNAVAILABLE",
            provider.packageGeneration)
        return result
    }

    override fun observe(mediaId: Int, watchedProgress: Int): Flow<ProviderNavigationProductState> =
        observe(mediaId, watchedProgress, null)

    override fun observe(mediaId: Int, watchedProgress: Int, basis: AniListReleaseBasis?): Flow<ProviderNavigationProductState> =
        combine(policy.policy, sources.sources,
            store.state.map { it.copy(navigationStatus = null, syncStatistics = emptyMap()) }.distinctUntilChanged(),
            activeSourceRows(), activeSourceMappings()) { _, _, _, _, _ -> Unit }
            .mapLatest { buildState(mediaId, watchedProgress, basis) }
            .onStart { emit(ProviderNavigationProductState(loading = true)) }
            .catch { error ->
                if (error is CancellationException) throw error
                emit(ProviderNavigationProductState(failure = NavigationUnavailableReason.PROVIDER_UNAVAILABLE,
                    backlog = WatchBacklog.resolve(watchedProgress, basis, emptyList())))
            }.flowOn(Dispatchers.IO)

    /** R04: invalidation follows only the rows folded for the exact active source. */
    private fun activeSourceRows() = policy.policy.map { it.activeReleaseSource }.distinctUntilChanged().flatMapLatest { active ->
        if (active == null) flowOf(emptyList<com.axiel7.anihyou.release.data.db.SourceReleaseProjectionEntity>()) else database.reconciliationDao().observeSourceProjections(
            active.sourceId, active.extensionId, active.publisherId, active.providerId)
    }

    /** Mapping changes must update open details without waiting for another release sync. */
    private fun activeSourceMappings() = policy.policy.map { it.activeReleaseSource }.distinctUntilChanged().flatMapLatest { active ->
        if (active == null) flowOf(emptyList<com.axiel7.anihyou.release.data.db.ExternalMappingEntity>()) else
            database.matchingDao().observeEffectiveAniListMappings(active.sourceId, active.extensionId,
                active.publisherId, active.providerId,
                com.axiel7.anihyou.release.data.repository.MappingEntryIds.sourceKey(active))
    }

    private suspend fun overviewCoordinate(mediaId: Int, provider: NavigationProvider): ProviderCoordinate? {
        val explicit = store.state.value.segments.filter { it.key == provider.key && it.mediaId == mediaId }
            .map { ProviderCoordinate(it.key, mediaId, null, it.seriesKey, null, null) }.distinct()
        if (explicit.isNotEmpty()) return explicit.singleOrNull()
        val kept = catalog?.binding(provider.key, mediaId)
        if (kept?.byUser == true) return ProviderCoordinate(provider.key, mediaId, null, kept.seriesKey, null, null)
        // Source-bound identities are provider-neutral. An overview never needs episode numbering.
        val dao = database.matchingDao()
        val bindings = dao.observeSourceBoundAniListMappings(provider.key.sourceId, provider.key.extensionId,
            provider.key.publisherId, provider.key.providerId).first()
        val direct = bindings.filter { it.externalId == mediaId.toString() }
        val stored = store.state.value
        val part = stored.mediaNumbering.singleOrNull { it.mediaId == mediaId }?.let {
            com.axiel7.anihyou.release.data.repository.partOverviewBinding(it, bindings, stored.mediaNumbering)
        }
        val slugs = (direct + listOfNotNull(part)).map { it.siteSlug }.distinct()
        if (slugs.isNotEmpty()) return slugs.singleOrNull()?.let {
            ProviderCoordinate(provider.key, mediaId, null, it, null, null)
        }
        // Compatibility with old AniWorld provider-wide bindings; other providers must use their own source identity.
        if (provider.key.providerId == "aniworld") {
            val legacy = dao.effectiveOverviewMappings(provider.key.sourceId, provider.key.extensionId,
                provider.key.publisherId, provider.key.providerId,
                com.axiel7.anihyou.release.data.repository.MappingEntryIds.sourceKey(provider.key), mediaId.toString())
                .map { it.siteSlug }.distinct()
            if (legacy.isNotEmpty()) return legacy.singleOrNull()?.let {
                ProviderCoordinate(provider.key, mediaId, null, it, null, null)
            }
        }
        // A series found unambiguously in the provider's full list earlier.
        return kept?.let { ProviderCoordinate(provider.key, mediaId, null, it.seriesKey, null, null) }
    }

    private sealed interface SeriesResolution {
        data class Series(val coordinate: ProviderCoordinate) : SeriesResolution
        data class Result(val result: ProviderNavigationResult) : SeriesResolution
    }

    /**
     * The series for [mediaId]: the mapped one, else the one the provider's full list names unambiguously (kept from then
     * on). Several possible series ask the user; a title the list does not have, or no list, is a reason.
     */
    private suspend fun series(mediaId: Int, provider: NavigationProvider, hint: NavigationMediaHint?): SeriesResolution {
        overviewCoordinate(mediaId, provider)?.let { return SeriesResolution.Series(it) }
        val catalog = catalog
        fun result(reason: NavigationUnavailableReason) =
            SeriesResolution.Result(ProviderNavigationResult.Unavailable(reason))
        if (catalog == null || hint == null || NavigationCapability.OVERVIEW_NAVIGATION !in provider.capabilities)
            return result(NavigationUnavailableReason.MISSING_MAPPING)
        return when (val lookup = catalog.lookup(provider, hint)) {
            SeriesLookup.Unavailable -> result(NavigationUnavailableReason.CATALOG_UNAVAILABLE)
            is SeriesLookup.Match -> when (val match = lookup.match) {
                SeriesCatalogMatch.NotFound -> result(NavigationUnavailableReason.NOT_IN_CATALOG)
                is SeriesCatalogMatch.Ambiguous ->
                    SeriesResolution.Result(ProviderNavigationResult.ChooseSeries(provider, match.candidates))
                is SeriesCatalogMatch.Found -> {
                    AppLog.i("navigation") {
                        "catalog match media=$mediaId series=${match.entry.providerSeriesKey} season=${match.season} " +
                            "part=${match.part} byTitle=${match.byTitle}"
                    }
                    catalog.bind(SeriesBinding(provider.key, mediaId, match.entry.providerSeriesKey, byUser = false))
                    SeriesResolution.Series(ProviderCoordinate(provider.key, mediaId, null,
                        match.entry.providerSeriesKey, null, null))
                }
            }
        }
    }

    /**
     * Learns provider season and numbering for the next episode from the series page, and keeps them as a mapping when
     * they are certain: the season is named or the only one that fits, and the provider counts the same episodes as
     * AniList. Null when that cannot be told without guessing.
     */
    private suspend fun learnSegment(mediaId: Int, watched: Int, provider: NavigationProvider, seriesKey: String,
        hint: NavigationMediaHint): ProviderEpisodeSegment? {
        val asked = watched + 1
        val first = gateway.season(provider, seriesKey, null) ?: return null
        // A mapped series the list does not have still gets the season marks of the AniList titles.
        val match = catalog?.describe(provider.key, seriesKey, hint)
            ?: SeriesCatalogMatcher(listOf(CatalogEntryV1(seriesKey, seriesKey.replace('-', ' '), emptyList())))
                .describe(seriesKey, hint) ?: return null
        val season = SeriesSeasonChoice.season(first.seasons, match, hint.hasPrequel)
        val episodes = when (season) {
            null -> null
            first.sourceSeason -> first.episodes
            else -> gateway.season(provider, seriesKey, season)?.takeIf { it.sourceSeason == season }?.episodes
        }
        val same = season != null && episodes != null && SeriesSeasonChoice.sameNumbering(episodes, hint, asked)
        AppLog.i("navigation") {
            "season media=$mediaId series=$seriesKey seasons=${first.seasons} chosen=$season " +
                "episodes=${episodes?.size} total=${hint.totalEpisodes} releasing=${hint.releasing} " +
                "prequel=${hint.hasPrequel} asked=$asked same=$same"
        }
        if (!same) return null
        val count = hint.totalEpisodes ?: episodes!!.mapNotNull { it.toIntOrNull() }.max()
        return ProviderEpisodeSegment(provider.key, mediaId, seriesKey, season!!, 1, 1, count)
    }

    /** The provider that "next episode" uses: the chosen one, else the first visible one that can open episodes. */
    private suspend fun watchProvider(): NavigationProvider? {
        val p = policy.policy.value
        val eligible = gateway.providers().filter {
            NavigationCapability.EPISODE_NAVIGATION in it.capabilities && p.preferencesFor(it.key).visibleInProviderField
        }
        p.preferredNavigationProvider?.let { preferred -> return eligible.singleOrNull { it.key == preferred } }
        return eligible.sortedWith(compareBy<NavigationProvider> {
            p.navigationProviderOrder.indexOf(it.key).let { index -> if (index < 0) Int.MAX_VALUE else index }
        }.thenBy { it.key.sourceId }.thenBy { it.key.extensionId }).firstOrNull()
    }

    private suspend fun buildState(mediaId: Int, watched: Int, basis: AniListReleaseBasis?): ProviderNavigationProductState {
        val p = policy.policy.value
        val sourceSnapshot = sources.sources.value
        val stored = store.state.value
        val providers = gateway.providers().filter { p.preferencesFor(it.key).visibleInProviderField }
            .sortedWith(compareBy<NavigationProvider> {
                p.navigationProviderOrder.indexOf(it.key).let { index -> if (index < 0) Int.MAX_VALUE else index }
            }.thenBy { it.key.sourceId }.thenBy { it.key.extensionId })
        val visible = providers.filter { NavigationCapability.OVERVIEW_NAVIGATION in it.capabilities }
        val active = p.activeReleaseSource
        val activeProvider = active?.let { sourceSnapshot.usableExtension(it) }
        val sourceReady = active != null && activeProvider != null && stored.source == active &&
            stored.releaseGeneration == p.releaseGeneration && stored.packageDigest == activeProvider.installedDigest &&
            stored.packageGeneration == activeProvider.packageGeneration
        // Numbering is read independently from release receipts. A failed sync does not erase AniList's backlog.
        var segments = stored.segments
        for (key in (providers.map { it.key } + listOfNotNull(active)).distinct()) {
            val bindings = database.matchingDao().observeSourceBoundAniListMappings(
                key.sourceId, key.extensionId, key.publisherId, key.providerId).first()
            segments = com.axiel7.anihyou.release.data.repository.effectiveEpisodeSegments(
                key, bindings, segments, stored.mediaNumbering)
        }
        val facts = mutableListOf<BacklogEpisodeEvidence>()
        var missingEpisodeMapping = false
        if (sourceReady) {
            val activeOverview = providers.singleOrNull { it.key == active }?.let { overviewCoordinate(mediaId, it) }
            val unambiguousFacts = stored.installments.groupBy { it.projectionKey }.values
                .mapNotNull { it.distinct().singleOrNull() }
            for (fact in unambiguousFacts.filter { it.track == "DE_SUB" }) {
                val number = runCatching { BigDecimal(fact.providerEpisode) }.getOrNull() ?: continue
                val candidates = segments.filter { it.key == active && it.mediaId == mediaId &&
                    it.seriesKey == fact.seriesKey && it.sourceSeason == fact.sourceSeason &&
                    it.canonicalEpisode(number) != null }
                val segment = candidates.singleOrNull()
                if (segment == null) {
                    if (activeOverview?.seriesKey == fact.seriesKey && (activeOverview.sourceSeason == null || activeOverview.sourceSeason == fact.sourceSeason))
                        missingEpisodeMapping = true
                    continue
                }
                val canonical = runCatching { segment.canonicalEpisode(number)?.intValueExact() }.getOrNull() ?: continue
                val state = reconciliation.getForSource(checkNotNull(active), fact.projectionKey) ?: continue
                if (state.phase == ReleasePhase.CONFLICT || state.conflicts.any { it.open }) continue
                if (state.underlyingPhase == ReleasePhase.RELEASED && state.authority != ReleaseAuthority.NONE) {
                    facts += BacklogEpisodeEvidence(canonical, released = true)
                } else if (state.underlyingPhase in setOf(ReleasePhase.EXPECTED, ReleasePhase.CONFIRMED)) {
                    // Prediction alone and absence from Recent never prove non-release.
                    val forecast = state.forecastEvidenceId?.let { database.reconciliationDao().evidenceById(it) }
                    if (forecast != null && !forecast.approximateTime) {
                        facts += BacklogEpisodeEvidence(canonical, released = false,
                            forecastAt = state.forecastAt,
                            observedAt = runCatching { java.time.Instant.parse(forecast.observedAt) }.getOrNull())
                    }
                }
            }
        }
        val backlog = WatchBacklog.resolve(watched, basis, facts)
        val number = BigDecimal(watched.toLong() + 1)
        val coordinates = providers.mapNotNull { provider ->
            ProviderEpisodeMapper.coordinate(segments, provider.key, mediaId, number, provider.supportedTracks)
        }
        var next = resolver.resolveNext(mediaId, watched, backlog.count, p, providers, coordinates)
        if (basis == null && watched >= 0 && backlog.count == null) {
            next = WatchNextState.Unavailable(when {
                active == null -> NavigationUnavailableReason.NO_ACTIVE_SOURCE
                !sourceReady -> NavigationUnavailableReason.RELEASE_SOURCE_UNAVAILABLE
                missingEpisodeMapping || coordinates.isEmpty() -> NavigationUnavailableReason.MISSING_MAPPING
                else -> NavigationUnavailableReason.NO_RELEASED_UNWATCHED
            })
        }
        if (policy.policy.value != p || store.state.value.copy(navigationStatus = null, syncStatistics = emptyMap()) !=
                stored.copy(navigationStatus = null, syncStatistics = emptyMap()) || sources.sources.value != sourceSnapshot)
            return ProviderNavigationProductState(failure = NavigationUnavailableReason.STALE_RESULT)
        AppLog.i("navigation") {
            "media=$mediaId progress=$watched anilistThrough=${basis?.releasedThrough()} " +
                "sourceReady=$sourceReady sourceFacts=${facts.size} releasedThrough=${backlog.releasedThrough} " +
                "backlog=${backlog.count} requestedEpisode=$number visible=${visible.size} " +
                "segments=${segments.count { it.mediaId == mediaId }} watchNext=${next::class.simpleName} " +
                "reason=${(next as? WatchNextState.Unavailable)?.reason}"
        }
        // Observation computes the count and coordinate only. Network navigation happens on an explicit click.
        return ProviderNavigationProductState(visible, next, mappingProviders = providers,
            activeReleaseSource = active, backlog = backlog)
    }

    override suspend fun overview(mediaId: Int, key: ExtensionSelectionKey): ProviderNavigationResult {
        val provider = gateway.providers().singleOrNull { it.key == key }
            ?: return ProviderNavigationResult.Unavailable(NavigationUnavailableReason.PROVIDER_UNAVAILABLE)
        val coordinate = overviewCoordinate(mediaId, provider)
            ?: return ProviderNavigationResult.Unavailable(NavigationUnavailableReason.MISSING_MAPPING)
        val resolved = resolveTarget(coordinate, NavigationTargetKind.OVERVIEW, provider)
        if (overviewCoordinate(mediaId, provider) != coordinate)
            return ProviderNavigationResult.Unavailable(NavigationUnavailableReason.STALE_RESULT)
        return resolved
    }
    override suspend fun overview(mediaId: Int, key: ExtensionSelectionKey, hint: NavigationMediaHint?): ProviderNavigationResult =
        withContext(Dispatchers.IO) {
            val provider = gateway.providers().singleOrNull { it.key == key }
                ?: return@withContext ProviderNavigationResult.Unavailable(NavigationUnavailableReason.PROVIDER_UNAVAILABLE)
            when (val series = series(mediaId, provider, hint)) {
                is SeriesResolution.Result -> series.result
                is SeriesResolution.Series -> resolveTarget(series.coordinate, NavigationTargetKind.OVERVIEW, provider)
            }
        }

    override suspend fun watchNext(mediaId: Int, watchedProgress: Int, basis: AniListReleaseBasis?,
        hint: NavigationMediaHint?): ProviderNavigationResult = withContext(Dispatchers.IO) {
        val direct = watchNext(mediaId, watchedProgress, basis)
        if (hint == null || (direct as? ProviderNavigationResult.Unavailable)?.reason !=
                NavigationUnavailableReason.MISSING_MAPPING) return@withContext direct
        val provider = watchProvider() ?: return@withContext direct
        val series = when (val resolved = series(mediaId, provider, hint)) {
            is SeriesResolution.Result -> return@withContext resolved.result
            is SeriesResolution.Series -> resolved.coordinate
        }
        // A season and numbering that are certain become a mapping and open the episode; anything else opens the series.
        val segment = learnSegment(mediaId, watchedProgress, provider, series.seriesKey, hint)
        if (segment != null) {
            store.upsertSegment(segment)
            val learned = watchNext(mediaId, watchedProgress, basis)
            if (learned is ProviderNavigationResult.Ready) return@withContext learned
            AppLog.w("navigation") { "learned segment did not resolve: ${(learned as? ProviderNavigationResult.Unavailable)?.reason}" }
        }
        resolveTarget(series, NavigationTargetKind.OVERVIEW, provider)
    }

    override suspend fun chooseSeries(mediaId: Int, key: ExtensionSelectionKey, seriesKey: String) {
        withContext(Dispatchers.IO) { catalog?.bind(SeriesBinding(key, mediaId, seriesKey, byUser = true)) }
    }

    override suspend fun refreshCatalog(key: ExtensionSelectionKey): CatalogRefreshResult = withContext(Dispatchers.IO) {
        val catalog = catalog ?: return@withContext CatalogRefreshResult.UNSUPPORTED
        val provider = gateway.providers().singleOrNull { it.key == key && NavigationCapability.OVERVIEW_NAVIGATION in it.capabilities }
            ?: return@withContext CatalogRefreshResult.UNSUPPORTED
        catalog.refresh(provider, onDemand = true)
    }

    override suspend fun refreshDueCatalogs() {
        val catalog = catalog ?: return
        withContext(Dispatchers.IO) {
            val p = policy.policy.value
            gateway.providers().filter {
                NavigationCapability.OVERVIEW_NAVIGATION in it.capabilities && p.preferencesFor(it.key).visibleInProviderField
            }.forEach { catalog.refresh(it, onDemand = false) }
        }
    }

    override suspend fun watchNext(mediaId: Int, watchedProgress: Int): ProviderNavigationResult =
        watchNext(mediaId, watchedProgress, null)

    override suspend fun watchNext(mediaId: Int, watchedProgress: Int, basis: AniListReleaseBasis?): ProviderNavigationResult {
        val state = buildState(mediaId, watchedProgress, basis)
        val next = state.watchNext as? WatchNextState.Candidate
            ?: return ProviderNavigationResult.Unavailable(state.failure ?:
                (state.watchNext as? WatchNextState.Unavailable)?.reason ?: NavigationUnavailableReason.CHOOSE_PROVIDER)
        AppLog.i("navigation") {
            "watch-next media=$mediaId progress=$watchedProgress backlog=${next.behindCount} " +
                "canonical=${next.episode} provider=${next.provider.key.providerId} " +
                "season=${next.coordinate.sourceSeason} providerEpisode=${next.coordinate.providerEpisode}"
        }
        val resolved = resolveTarget(next.coordinate, NavigationTargetKind.EPISODE, next.provider)
        // A mapping/reset, release correction or provider change while resolving invalidates the target.
        val latest = buildState(mediaId, watchedProgress, basis)
        if (latest.failure != null || latest.watchNext != next)
            return ProviderNavigationResult.Unavailable(NavigationUnavailableReason.STALE_RESULT)
        return resolved
    }
    override suspend fun preferProvider(key: ExtensionSelectionKey) = policy.selectNavigationProvider(key)
    override suspend fun launch(target: ValidatedNavigationTarget): ProviderNavigationResult {
        val result = coordinator.launch(target, launcher)
        store.recordNavigation(target.provider.key, target.provider.packageDigest,
            if (result is ProviderNavigationResult.Ready) "LAUNCHED" else "LAUNCH_REJECTED",
            target.provider.packageGeneration)
        return result
    }
    override suspend fun setEpisodeMapping(segment: ProviderEpisodeSegment) {
        require(gateway.providers().any { it.key == segment.key }) { "mapping provider unavailable" }
        store.upsertSegment(segment)
    }
}
