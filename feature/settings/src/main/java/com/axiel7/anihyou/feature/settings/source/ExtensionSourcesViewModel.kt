package com.axiel7.anihyou.feature.settings.source

import com.axiel7.anihyou.release.core.log.AppLog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.axiel7.anihyou.release.core.source.AddExtensionSourceResult
import com.axiel7.anihyou.release.core.source.UnverifiedSourcePreview
import com.axiel7.anihyou.release.core.source.ExtensionPreferences
import com.axiel7.anihyou.release.core.source.ExtensionProductPolicy
import com.axiel7.anihyou.release.core.source.ExtensionProductPolicyRepository
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import com.axiel7.anihyou.release.core.source.ExtensionSource
import com.axiel7.anihyou.release.core.source.ExtensionSourceRepository
import com.axiel7.anihyou.release.core.source.ExtensionUpdateState
import com.axiel7.anihyou.release.core.source.selectionKey
import com.axiel7.anihyou.release.core.source.usableExtension
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class ExtensionSourcesUiState(
    val sources: List<ExtensionSource> = emptyList(),
    /** The last manual series-list reload per provider; a key without a result is still loading. */
    val catalogRefresh: Map<ExtensionSelectionKey, com.axiel7.anihyou.release.core.navigation.CatalogRefreshResult?> = emptyMap(),
    val canRefreshCatalog: Boolean = false,
    val productPolicy: ExtensionProductPolicy = ExtensionProductPolicy(),
    val canEditProductPolicy: Boolean = false,
    /** The release notification switch of the extension data path; null when this build has no such setting. */
    val releaseNotificationsEnabled: Boolean? = null,
    /** Which anime may produce a release notification; null when this build has no such setting. */
    val notificationScope: com.axiel7.anihyou.release.core.api.ReleaseNotificationScope? = null,
    /** True only while the old AniWorld lane of earlier builds is still switched on; it can be switched off here, never on. */
    val legacyLaneEnabled: Boolean = false,
    /** False when this build cannot authenticate any source; mutating repository actions are then not offered. */
    val trustAvailable: Boolean = true,
    val url: String = "",
    val isAdding: Boolean = false,
    val addResult: AddExtensionSourceResult? = null,
    /** A source with no independently verified identity, waiting for the user's explicit decision. */
    val trustPrompt: UnverifiedSourcePreview? = null,
    val actionFailed: Boolean = false,
    val busySourceIds: Set<String> = emptySet(),
    val diagnostics: Map<ExtensionSelectionKey, Map<String, String>> = emptyMap(),
    val statistics: Map<ExtensionSelectionKey, com.axiel7.anihyou.release.core.source.ExtensionUserStatistics> = emptyMap(),
    /** Pull-to-refresh of the management page: every enabled repository is being asked again. */
    val refreshingSources: Boolean = false,
    /** Pull-to-refresh of the data source pages: the release run asked for is not answered yet. */
    val refreshingReleases: Boolean = false,
)

interface ExtensionSourcesEvent {
    fun onUrlChanged(value: String)
    fun addSource()
    /** The user accepted exactly the source that the dialog showed. */
    fun confirmTrust() {}
    fun cancelTrust() {}
    fun setEnabled(sourceId: String, enabled: Boolean)
    fun removeSource(sourceId: String)
    fun refreshSource(sourceId: String)
    fun activate(sourceId: String, extensionId: String)
    /** Try a package again that failed its install check; this really starts a new attempt. */
    fun retry(sourceId: String, extensionId: String) = activate(sourceId, extensionId)
    fun selectActiveSource(key: ExtensionSelectionKey?)
    fun selectNavigationProvider(key: ExtensionSelectionKey?)
    fun setPreferences(key: ExtensionSelectionKey, preferences: ExtensionPreferences)
    fun removeExtension(sourceId: String, extensionId: String) {}
    fun rollback(sourceId: String, extensionId: String, expectedGeneration: Long, targetDigest: String) {}
    fun setProviderOrder(keys: List<ExtensionSelectionKey>) {}
    fun setProviderVisibility(key: ExtensionSelectionKey, visible: Boolean) {}
    fun resetProviderDisplay() {}
    fun setReleaseNotificationsEnabled(enabled: Boolean) {}
    /** Changes the choice of which anime are announced; applies from the next refresh on. */
    fun updateNotificationScope(transform: (com.axiel7.anihyou.release.core.api.ReleaseNotificationScope) -> com.axiel7.anihyou.release.core.api.ReleaseNotificationScope) {}
    fun disableLegacyLane() {}
    fun refreshDiagnostics() {}
    /** Asks the extension source for the release data right now, past the automatic hourly window. */
    fun refreshReleasesNow() {}
    /** Asks every enabled repository for its current metadata at once. */
    fun refreshAllSources() {}
    /** Installs every update that is offered and allowed, one repository after the other. */
    fun updateAll() {}
    fun clearActionFailure()
    /** Loads the provider's full series list now, at most every four hours. */
    fun refreshCatalog(key: ExtensionSelectionKey) {}
}

class ExtensionSourcesViewModel(
    private val repository: ExtensionSourceRepository,
    private val productPolicyRepository: ExtensionProductPolicyRepository? = null,
    private val diagnosticsRepository: com.axiel7.anihyou.release.core.source.ExtensionDiagnosticsRepository? = null,
    private val releasePreferencesRepository: com.axiel7.anihyou.release.core.api.ReleasePreferencesRepository? = null,
    private val releaseOutboxRepository: com.axiel7.anihyou.release.core.api.ReleaseOutboxRepository? = null,
    private val releaseRefreshScheduler: com.axiel7.anihyou.release.core.api.ExtensionReleaseRefreshScheduler? = null,
    private val statisticsRepository: com.axiel7.anihyou.release.core.source.ExtensionStatisticsRepository? = null,
    private val notificationScopeRepository: com.axiel7.anihyou.release.core.api.ReleaseNotificationScopeRepository? = null,
    private val navigationRepository: com.axiel7.anihyou.release.core.navigation.ProviderNavigationProductRepository? = null,
) : ViewModel(), ExtensionSourcesEvent {

    private val _uiState = MutableStateFlow(
        ExtensionSourcesUiState(canEditProductPolicy = productPolicyRepository != null, trustAvailable = repository.trustAvailable,
            canRefreshCatalog = navigationRepository != null),
    )

    override fun refreshCatalog(key: ExtensionSelectionKey) {
        val navigation = navigationRepository ?: return
        if (key in _uiState.value.catalogRefresh && _uiState.value.catalogRefresh[key] == null) return
        _uiState.update { it.copy(catalogRefresh = it.catalogRefresh + (key to null)) }
        viewModelScope.launch {
            val result = try {
                navigation.refreshCatalog(key)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                com.axiel7.anihyou.release.core.navigation.CatalogRefreshResult.FAILED
            }
            _uiState.update { it.copy(catalogRefresh = it.catalogRefresh + (key to result)) }
        }
    }
    val uiState = _uiState.asStateFlow()
    private val sourceActionLock = Any()

    init {
        viewModelScope.launch {
            repository.sources.collect { sources ->
                _uiState.update { it.copy(sources = sources,
                    diagnostics = if (it.sources == sources) it.diagnostics else emptyMap(),
                    statistics = if (it.sources == sources) it.statistics else emptyMap()) }
            }
        }
        productPolicyRepository?.let { policyRepository ->
            viewModelScope.launch {
                policyRepository.policy.collect { policy ->
                    _uiState.update { it.copy(productPolicy = policy,
                        diagnostics = if (it.productPolicy == policy) it.diagnostics else emptyMap(),
                        statistics = if (it.productPolicy == policy) it.statistics else emptyMap()) }
                }
            }
        }
        releasePreferencesRepository?.let { preferences ->
            viewModelScope.launch {
                preferences.releasePreferences.collect { value ->
                    _uiState.update {
                        it.copy(releaseNotificationsEnabled = value.notificationsEnabled, legacyLaneEnabled = value.selectedProvider != null)
                    }
                }
            }
        }
        notificationScopeRepository?.let { scopes ->
            viewModelScope.launch { scopes.scope.collect { value -> _uiState.update { it.copy(notificationScope = value) } } }
        }
        performAction { repository.restoreInstalled() }
        observeStatistics()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun observeStatistics() {
        val statistics = statisticsRepository ?: return
        val policy = productPolicyRepository ?: return
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(repository.sources, policy.policy) { sources, selection -> sources to selection }
                .flatMapLatest { (sources, selection) ->
                    val key = selection.activeReleaseSource
                    if (key == null) kotlinx.coroutines.flow.flowOf(Triple(sources, selection, emptyMap<ExtensionSelectionKey,
                        com.axiel7.anihyou.release.core.source.ExtensionUserStatistics>()))
                    else statistics.observe(key).map { value -> Triple(sources, selection, mapOf(key to value)) }
                }.collect { (sources, selection, values) ->
                    _uiState.update { if (it.sources == sources && it.productPolicy == selection)
                        it.copy(statistics = values) else it }
                }
        }
    }

    override fun disableLegacyLane() {
        AppLog.i("ui") { "user: old AniWorld lane switched off" }
        val preferences = releasePreferencesRepository ?: return
        viewModelScope.launch {
            preferences.setProviderEnabled(false)
            releaseOutboxRepository?.cancelPending("legacy AniWorld lane disabled", java.time.Instant.now())
        }
    }

    override fun setReleaseNotificationsEnabled(enabled: Boolean) {
        AppLog.i("ui") { "user: release notifications enabled=$enabled" }
        val preferences = releasePreferencesRepository ?: return
        viewModelScope.launch {
            preferences.setNotificationsEnabled(enabled)
            if (!enabled) {
                releaseOutboxRepository?.cancelPending("release notifications disabled", java.time.Instant.now())
            } else {
                // Asks the source now, so an episode that is already out is announced without waiting for the next slot.
                releaseRefreshScheduler?.scheduleNow()
            }
        }
    }

    override fun updateNotificationScope(
        transform: (com.axiel7.anihyou.release.core.api.ReleaseNotificationScope) -> com.axiel7.anihyou.release.core.api.ReleaseNotificationScope,
    ) {
        val scopes = notificationScopeRepository ?: return
        viewModelScope.launch {
            scopes.update(transform)
            AppLog.i("ui") { "user: notification scope is now ${scopes.scope.value}" }
            // A wider scope should announce what is already out without waiting for the next slot.
            releaseRefreshScheduler?.scheduleNow()
        }
    }

    override fun onUrlChanged(value: String) {
        _uiState.update { it.copy(url = value, addResult = null) }
    }

    override fun addSource() {
        AppLog.i("ui") { "user: add source" }
        val url = uiState.value.url.trim()
        if (url.isEmpty() || uiState.value.isAdding) return

        viewModelScope.launch {
            _uiState.update { it.copy(isAdding = true, addResult = null, actionFailed = false) }
            try {
                val result = repository.add(url)
                _uiState.update {
                    it.copy(
                        url = if (result is AddExtensionSourceResult.Added) "" else it.url,
                        isAdding = false,
                        // Nothing is stored yet: the dialog asks first, with what was actually received.
                        trustPrompt = (result as? AddExtensionSourceResult.NeedsTrustConfirmation)?.preview,
                        addResult = result.takeUnless { r -> r is AddExtensionSourceResult.NeedsTrustConfirmation },
                    )
                }
                // Foreground onboarding must not wait for constrained background work.
                // Refresh authenticates metadata only; package installation stays explicit.
                if (result is AddExtensionSourceResult.Added) {
                    performSourceAction(result.sourceId) { repository.refresh(result.sourceId) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(isAdding = false, actionFailed = true) }
            }
        }
    }

    override fun confirmTrust() {
        AppLog.i("ui") { "user: confirmed the trust dialog" }
        val preview = uiState.value.trustPrompt ?: return
        if (uiState.value.isAdding) return
        viewModelScope.launch {
            _uiState.update { it.copy(isAdding = true, addResult = null, actionFailed = false) }
            try {
                val result = repository.confirmUnverifiedSource(preview)
                _uiState.update {
                    it.copy(
                        url = if (result is AddExtensionSourceResult.Added) "" else it.url,
                        isAdding = false,
                        trustPrompt = null,
                        addResult = result,
                    )
                }
                if (result is AddExtensionSourceResult.Added) {
                    performSourceAction(result.sourceId) { repository.refresh(result.sourceId) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(isAdding = false, trustPrompt = null, actionFailed = true) }
            }
        }
    }

    override fun cancelTrust() {
        AppLog.i("ui") { "user: cancelled the trust dialog" }
        _uiState.update { it.copy(trustPrompt = null) }
    }

    override fun setEnabled(sourceId: String, enabled: Boolean) = performSourceAction(sourceId) {
        AppLog.i("ui") { "user: source $sourceId enabled=$enabled" }
        repository.setEnabled(sourceId, enabled)
    }

    override fun removeSource(sourceId: String) = performSourceAction(sourceId) {
        AppLog.i("ui") { "user: remove source $sourceId" }
        repository.remove(sourceId)
    }

    override fun refreshSource(sourceId: String) = performSourceAction(sourceId) {
        AppLog.i("ui") { "user: refresh source $sourceId" }
        repository.refresh(sourceId)
    }

    override fun activate(sourceId: String, extensionId: String) = performSourceAction(sourceId) {
        AppLog.i("ui") { "user: install/update extension $extensionId from source $sourceId" }
        repository.activate(sourceId, extensionId)
    }

    override fun retry(sourceId: String, extensionId: String) = performSourceAction(sourceId) {
        AppLog.i("ui") { "user: retry extension $extensionId from source $sourceId" }
        repository.retry(sourceId, extensionId)
    }

    override fun selectActiveSource(key: ExtensionSelectionKey?) = performPolicyAction {
        AppLog.i("ui") { "user: active release source -> ${key?.extensionId ?: "none"}" }
        if (key == null || isUsableEnabledExtension(key)) {
            productPolicyRepository?.selectActiveSource(key)
        } else {
            throw IllegalArgumentException("The selected active source is no longer usable")
        }
    }

    override fun selectNavigationProvider(key: ExtensionSelectionKey?) = performPolicyAction {
        AppLog.i("ui") { "user: preferred navigation provider -> ${key?.extensionId ?: "none"}" }
        if (key == null || isUsableNavigationProvider(key)) {
            productPolicyRepository?.selectNavigationProvider(key)
        } else {
            throw IllegalArgumentException("The selected navigation provider is no longer usable")
        }
    }

    override fun setPreferences(key: ExtensionSelectionKey, preferences: ExtensionPreferences) =
        performPolicyAction {
            if (!isUsableEnabledExtension(key)) {
                throw IllegalArgumentException("Preferences require a usable installed extension")
            }
            productPolicyRepository?.setPreferences(key, preferences)
        }

    override fun removeExtension(sourceId: String, extensionId: String) = performSourceAction(sourceId) {
        AppLog.i("ui") { "user: remove extension $extensionId" }
        repository.removeExtension(sourceId, extensionId)
    }

    override fun rollback(sourceId: String, extensionId: String, expectedGeneration: Long, targetDigest: String) =
        performSourceAction(sourceId) {
            repository.rollback(sourceId, extensionId, expectedGeneration, targetDigest)
        }

    override fun setProviderOrder(keys: List<ExtensionSelectionKey>) = performPolicyAction {
        AppLog.i("ui") { "user: provider order -> ${keys.map { it.extensionId }}" }
        productPolicyRepository?.setNavigationProviderOrder(keys)
    }
    override fun setProviderVisibility(key: ExtensionSelectionKey, visible: Boolean) = performPolicyAction {
        val extension = uiState.value.sources.usableExtension(key)
        require(extension != null && isUsableNavigationProvider(key))
        productPolicyRepository?.setProviderVisibility(key, visible, ExtensionPreferences.forTracks(extension.supportedTracks))
    }

    override fun resetProviderDisplay() = performPolicyAction {
        val keys = installedEntries(uiState.value).filter { it.second.supportsNavigation() }.map { it.first }
        productPolicyRepository?.resetProviderDisplay(keys)
    }

    override fun refreshReleasesNow() {
        AppLog.i("ui") { "user: refresh releases now (scheduler present=${releaseRefreshScheduler != null})" }
        val scheduler = releaseRefreshScheduler ?: return
        if (_uiState.value.refreshingReleases) return
        val active = _uiState.value.productPolicy.activeReleaseSource
        val before = active?.let { _uiState.value.statistics[it]?.lastUpdatedAt }
        scheduler.scheduleNow()
        // Without numbers to watch (no statistics, no active source) there is no answer to wait for.
        if (statisticsRepository == null || _uiState.value.productPolicy.activeReleaseSource == null) return
        _uiState.update { it.copy(refreshingReleases = true) }
        viewModelScope.launch {
            // The run is background work: the indicator ends with its new numbers, or after a bounded wait.
            try {
                kotlinx.coroutines.withTimeoutOrNull(RELEASES_REFRESH_WAIT_MILLIS) {
                    // A completed run stamps the active source's statistics with a new time.
                    uiState.first { state -> state.statistics[active]?.lastUpdatedAt.let { it != null && it != before } }
                }
            } finally {
                _uiState.update { it.copy(refreshingReleases = false) }
            }
        }
    }

    override fun refreshAllSources() {
        if (_uiState.value.refreshingSources || !_uiState.value.trustAvailable) return
        val ids = _uiState.value.sources.filter { it.enabled }.map { it.id }.filter(::claim)
        AppLog.i("ui") { "user: refresh all sources (${ids.size})" }
        if (ids.isEmpty()) return
        _uiState.update { it.copy(refreshingSources = true) }
        viewModelScope.launch {
            try {
                // The repositories are independent: asking them side by side ends with the slowest one, not their sum.
                kotlinx.coroutines.coroutineScope {
                    ids.forEach { id -> launch { runClaimed(id) { repository.refresh(id) } } }
                }
            } finally {
                _uiState.update { it.copy(refreshingSources = false) }
            }
        }
    }

    override fun updateAll() {
        val state = _uiState.value
        if (!state.trustAvailable) return
        val bySource = state.sources.filter { it.enabled }.associate { source ->
            source.id to source.extensions.filter { it.updateAvailable && it.activationAllowed }.map { it.extensionId }
        }.filterValues { it.isNotEmpty() }
        AppLog.i("ui") { "user: update all (${bySource.values.sumOf { it.size }} extensions)" }
        bySource.forEach { (sourceId, extensions) ->
            // One repository's packages one after the other: the source holds one operation at a time.
            performSourceAction(sourceId) { extensions.forEach { repository.activate(sourceId, it) } }
        }
    }

    override fun refreshDiagnostics() = performAction {
        val snapshot = uiState.value
        val keys = snapshot.sources.flatMap { source -> source.extensions.mapNotNull { source.selectionKey(it) } }
        val details = keys.associateWith { diagnosticsRepository?.inspect(it) ?: repository.diagnostics(it) }
        _uiState.update { if (it.sources == snapshot.sources && it.productPolicy == snapshot.productPolicy)
            it.copy(diagnostics = details) else it }
    }

    override fun clearActionFailure() {
        _uiState.update { it.copy(actionFailed = false) }
    }

    private fun performAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(actionFailed = false) }
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(actionFailed = true) }
            }
        }
    }

    /** Claim the source before launching so sibling extension taps cannot race the coroutine. */
    private fun performSourceAction(sourceId: String, action: suspend () -> Unit) {
        if (!claim(sourceId)) return
        viewModelScope.launch { runClaimed(sourceId, action) }
    }

    /** Marks the source busy unless an action of it already runs; true when this caller owns it now. */
    private fun claim(sourceId: String): Boolean = synchronized(sourceActionLock) {
        val current = _uiState.value
        val sourceOperationActive = current.sources.any { source ->
            source.id == sourceId && source.extensions.any { it.updateState.isInFlight() }
        }
        if (sourceId in current.busySourceIds || sourceOperationActive) {
            false
        } else {
            _uiState.update { it.copy(busySourceIds = it.busySourceIds + sourceId) }
            true
        }
    }

    /** Runs the action of a claimed source and always releases the claim. */
    private suspend fun runClaimed(sourceId: String, action: suspend () -> Unit) {
        _uiState.update { it.copy(actionFailed = false) }
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _uiState.update { it.copy(actionFailed = true) }
        } finally {
            synchronized(sourceActionLock) {
                _uiState.update { it.copy(busySourceIds = it.busySourceIds - sourceId) }
            }
        }
    }

    private fun performPolicyAction(action: suspend () -> Unit) {
        if (productPolicyRepository == null) return
        val state = uiState.value
        if (state.busySourceIds.isNotEmpty() || state.sources.any { source ->
                source.extensions.any { it.updateState.isInFlight() }
            }) return
        performAction(action)
    }

    private fun isUsableEnabledExtension(key: ExtensionSelectionKey): Boolean =
        uiState.value.sources.usableExtension(key) != null

    private fun isUsableNavigationProvider(key: ExtensionSelectionKey): Boolean =
        uiState.value.sources.any { source ->
            source.id == key.sourceId && source.enabled && source.extensions.any { extension ->
                    source.selectionKey(extension) == key &&
                    extension.capabilities.any { it == "OVERVIEW_NAVIGATION" || it == "EPISODE_NAVIGATION" } &&
                    extension.installedDigest != null && extension.installedUsable
            }
        }

    private fun ExtensionUpdateState.isInFlight(): Boolean = when (this) {
        ExtensionUpdateState.CHECKING,
        ExtensionUpdateState.DOWNLOADING,
        ExtensionUpdateState.VERIFYING,
        ExtensionUpdateState.STAGING,
        ExtensionUpdateState.ACTIVATING,
        ExtensionUpdateState.ROLLING_BACK -> true
        else -> false
    }
}

private const val RELEASES_REFRESH_WAIT_MILLIS = 30_000L
