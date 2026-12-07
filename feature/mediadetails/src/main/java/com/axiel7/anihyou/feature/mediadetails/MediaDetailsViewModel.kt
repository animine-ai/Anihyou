package com.axiel7.anihyou.feature.mediadetails

import androidx.lifecycle.viewModelScope
import com.axiel7.anihyou.core.base.DataResult
import com.axiel7.anihyou.core.base.PagedResult
import com.axiel7.anihyou.core.common.viewmodel.UiStateViewModel
import com.axiel7.anihyou.release.core.api.EmptyReleasePresentationRepository
import com.axiel7.anihyou.release.core.api.ReleasePresentationRepository
import com.axiel7.anihyou.release.core.api.MatchingManagementRepository
import com.axiel7.anihyou.release.core.api.DetailMappingRequest
import com.axiel7.anihyou.core.model.media.isAnime
import com.axiel7.anihyou.core.domain.repository.AnimeNotificationsRepository
import com.axiel7.anihyou.core.domain.repository.CustomLinksRepository
import com.axiel7.anihyou.core.domain.repository.DefaultPreferencesRepository
import com.axiel7.anihyou.core.domain.repository.FavoriteRepository
import com.axiel7.anihyou.core.domain.repository.MediaRepository
import com.axiel7.anihyou.core.model.stats.overview.ScoreDistribution.Companion.asStat
import com.axiel7.anihyou.core.model.stats.overview.StatusDistribution.Companion.asStat
import com.axiel7.anihyou.core.network.MediaDetailsQuery
import com.axiel7.anihyou.core.network.MediaRelationsAndRecommendationsQuery
import com.axiel7.anihyou.core.network.fragment.BasicMediaListEntry
import com.axiel7.anihyou.core.network.fragment.MediaCharacter
import com.axiel7.anihyou.core.network.fragment.MediaRecommended
import com.axiel7.anihyou.core.network.type.MediaRelation
import com.axiel7.anihyou.core.network.type.MediaStatus
import com.axiel7.anihyou.core.network.type.MediaType
import com.axiel7.anihyou.core.network.type.RecommendationRating
import com.axiel7.anihyou.core.resources.R
import com.axiel7.anihyou.core.ui.common.navigation.Route
import com.axiel7.anihyou.release.core.navigation.AniListReleaseBasis
import com.axiel7.anihyou.release.core.navigation.EmptyProviderNavigationProductRepository
import com.axiel7.anihyou.release.core.navigation.NavigationMediaHint
import com.axiel7.anihyou.release.core.navigation.NavigationUnavailableReason
import com.axiel7.anihyou.release.core.navigation.ProviderNavigationProductRepository
import com.axiel7.anihyou.release.core.navigation.ProviderNavigationResult
import com.axiel7.anihyou.release.core.navigation.ProviderEpisodeSegment
import com.axiel7.anihyou.release.core.navigation.WatchNextState
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import com.axiel7.anihyou.release.core.extension.NavigationCapability
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.annotation.InjectedParam

class MediaDetailsViewModel(
    @InjectedParam private val arguments: Route.MediaDetails,
    defaultPreferencesRepository: DefaultPreferencesRepository,
    customLinksRepository: CustomLinksRepository,
    private val mediaRepository: MediaRepository,
    private val favoriteRepository: FavoriteRepository,
    private val animeNotificationsRepository: AnimeNotificationsRepository,
    private val matchingManagementRepository: MatchingManagementRepository,
    private val releasePresentationRepository: ReleasePresentationRepository = EmptyReleasePresentationRepository,
    private val providerNavigationProductRepository: ProviderNavigationProductRepository =
        EmptyProviderNavigationProductRepository,
) : UiStateViewModel<MediaDetailsUiState>(), MediaDetailsEvent {

    override val initialState = MediaDetailsUiState(isLoggedIn = arguments.isLoggedIn)

    private var notificationAllowanceBaseline: Triple<Boolean, Boolean, Boolean>? = null
    private var navigationActionJob: Job? = null
    private var navigationActionId = 0L
    private var episodeMappingJob: Job? = null

    override fun openProviderOverview(key: ExtensionSelectionKey) {
        val state = mutableUiState.value
        val mediaId = state.details?.id ?: return
        val provider = state.extensionNavigation.providers.singleOrNull { it.key == key } ?: return
        if (NavigationCapability.OVERVIEW_NAVIGATION !in provider.capabilities) return
        val action = ProviderNavigationAction.Overview(key)

        runNavigationAction(action) {
            val hint = navigationHint()
            launchOrReason(action, providerNavigationProductRepository.overview(mediaId, key, hint))
        }
    }

    override fun openWatchNext() {
        val currentState = mutableUiState.value
        val details = currentState.details ?: return
        val mediaId = details.id
        val watchedProgress = details.mediaListEntry?.basicMediaListEntry?.progress ?: return
        val basis = details.watchReleaseBasis()

        // Resolve from the click-time ID and progress because observe() may still expose an older target.
        runNavigationAction(ProviderNavigationAction.WatchNext) {
            val hint = navigationHint()
            val resolved = providerNavigationProductRepository.watchNext(mediaId, watchedProgress, basis, hint)
            val latestDetails = mutableUiState.value.details
            val latestProgress = latestDetails?.mediaListEntry?.basicMediaListEntry?.progress
            if (latestDetails?.id != mediaId || latestProgress != watchedProgress || latestDetails?.watchReleaseBasis() != basis) {
                return@runNavigationAction NavigationUnavailableReason.STALE_RESULT
            }

            launchOrReason(ProviderNavigationAction.WatchNext, resolved)
        }
    }

    override fun dismissNavigationError() {
        mutableUiState.update { it.copy(navigationError = null) }
    }

    override fun dismissSeriesChoice() {
        mutableUiState.update { it.copy(seriesChoice = null) }
    }

    override fun chooseSeries(seriesKey: String) {
        val state = mutableUiState.value
        val choice = state.seriesChoice ?: return
        val mediaId = state.details?.id ?: return
        if (choice.candidates.none { it.seriesKey == seriesKey }) return
        mutableUiState.update { it.copy(seriesChoice = null) }
        viewModelScope.launch {
            try {
                providerNavigationProductRepository.chooseSeries(mediaId, choice.providerKey, seriesKey)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.update { it.copy(navigationError = NavigationUnavailableReason.LAUNCH_FAILED) }
                return@launch
            }
            when (val action = choice.action) {
                is ProviderNavigationAction.Overview -> openProviderOverview(action.key)
                ProviderNavigationAction.WatchNext -> openWatchNext()
            }
        }
    }

    /** Opens a ready target; a list of possible series becomes the choice dialog. Returns why nothing opened. */
    private suspend fun launchOrReason(action: ProviderNavigationAction, resolved: ProviderNavigationResult) =
        when (resolved) {
            is ProviderNavigationResult.Ready ->
                providerNavigationProductRepository.launch(resolved.target).unavailableReasonOrNull()
            is ProviderNavigationResult.Unavailable -> resolved.reason
            is ProviderNavigationResult.ChooseSeries -> {
                mutableUiState.update {
                    it.copy(seriesChoice = ProviderSeriesChoice(action, resolved.provider.key,
                        resolved.provider.displayName, resolved.candidates))
                }
                null
            }
        }

    /**
     * Every AniList name, the episode total and whether a prequel exists, so a provider's full list can name the series
     * and season. Relations are loaded on demand when the tab was never opened; without them the season is not guessed.
     */
    private suspend fun navigationHint(): NavigationMediaHint? {
        val details = mutableUiState.value.details ?: return null
        val titles = listOfNotNull(details.title?.romaji, details.title?.english, details.title?.native,
            details.title?.userPreferred) + details.synonyms.orEmpty().filterNotNull()
        val relations = mutableUiState.value.relationsAndRecommendations ?: withTimeoutOrNull(RELATIONS_TIMEOUT_MILLIS) {
            mediaRepository.getMediaRelationsAndRecommendations(mediaId = details.id)
                .firstOrNull { it !is DataResult.Loading }
                ?.let { (it as? DataResult.Success)?.data }
                ?.also { data -> mutableUiState.update { it.copy(relationsAndRecommendations = data) } }
        }
        val hasPrequel = relations?.relations?.any {
            it.mediaRelated.relationType == MediaRelation.PREQUEL &&
                it.mediaRelated.node?.basicMediaDetails?.type == MediaType.ANIME
        }
        return NavigationMediaHint(
            titles = titles.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(64),
            totalEpisodes = details.basicMediaDetails.episodes,
            releasing = details.status == MediaStatus.RELEASING,
            hasPrequel = hasPrequel,
        )
    }

    override fun chooseNavigationProvider(key: ExtensionSelectionKey) {
        val choices = (mutableUiState.value.extensionNavigation.watchNext as? WatchNextState.ChooseProvider)
            ?.providers ?: return
        if (choices.size <= 1 || choices.none { it.key == key }) return

        runNavigationAction(pending = null, failureOnException = NavigationUnavailableReason.PROVIDER_UNAVAILABLE) {
            providerNavigationProductRepository.preferProvider(key)
            null
        }
    }

    override fun saveProviderEpisodeMapping(
        key: ExtensionSelectionKey,
        seriesKey: String,
        providerSeason: Int,
        providerFirstEpisode: Int,
        anilistFirstEpisode: Int,
        episodeCount: Int,
    ) {
        val state = mutableUiState.value
        if (state.episodeMappingSaveState == EpisodeMappingSaveState.SAVING) return
        val mediaId = state.details?.id ?: return
        val provider = state.extensionNavigation.mappingProviders.singleOrNull { it.key == key }
        if (provider == null || NavigationCapability.EPISODE_NAVIGATION !in provider.capabilities ||
            !isValidProviderSeriesKey(seriesKey)
        ) {
            mutableUiState.update { it.copy(episodeMappingSaveState = EpisodeMappingSaveState.FAILED) }
            return
        }

        val segment = try {
            ProviderEpisodeSegment(
                key = key,
                mediaId = mediaId,
                seriesKey = seriesKey,
                sourceSeason = providerSeason,
                providerFirst = providerFirstEpisode,
                canonicalFirst = anilistFirstEpisode,
                count = episodeCount,
            )
        } catch (_: IllegalArgumentException) {
            mutableUiState.update { it.copy(episodeMappingSaveState = EpisodeMappingSaveState.FAILED) }
            return
        }

        episodeMappingJob?.cancel()
        mutableUiState.update { it.copy(episodeMappingSaveState = EpisodeMappingSaveState.SAVING) }
        episodeMappingJob = viewModelScope.launch {
            try {
                providerNavigationProductRepository.setEpisodeMapping(segment)
                mutableUiState.update { it.copy(episodeMappingSaveState = EpisodeMappingSaveState.SAVED) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.update { it.copy(episodeMappingSaveState = EpisodeMappingSaveState.FAILED) }
            }
        }
    }

    override fun clearEpisodeMappingFeedback() {
        mutableUiState.update { state ->
            if (state.episodeMappingSaveState == EpisodeMappingSaveState.SAVING) state
            else state.copy(episodeMappingSaveState = EpisodeMappingSaveState.IDLE)
        }
    }

    private fun ProviderNavigationResult.unavailableReasonOrNull() =
        (this as? ProviderNavigationResult.Unavailable)?.reason

    private fun runNavigationAction(
        pending: ProviderNavigationAction?,
        failureOnException: NavigationUnavailableReason = NavigationUnavailableReason.LAUNCH_FAILED,
        action: suspend () -> NavigationUnavailableReason?,
    ) {
        navigationActionJob?.cancel()
        val actionId = ++navigationActionId
        mutableUiState.update { state ->
            state.copy(navigationPending = pending ?: state.navigationPending, navigationError = null, seriesChoice = null,
                lastNavigationAction = pending)
        }
        navigationActionJob = viewModelScope.launch {
            var failure: NavigationUnavailableReason? = null
            try {
                failure = action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = failureOnException
            } finally {
                if (navigationActionId == actionId) {
                    mutableUiState.update { state -> state.copy(navigationPending = null, navigationError = failure) }
                }
            }
        }
    }

    override fun onUpdateListEntry(newListEntry: BasicMediaListEntry?) {
        if (mutableUiState.value.details?.mediaListEntry?.basicMediaListEntry != newListEntry) {
            mutableUiState.update { uiState ->
                uiState.copy(
                    details = uiState.details?.copy(
                        mediaListEntry = if (newListEntry != null) {
                            uiState.details.mediaListEntry?.copy(basicMediaListEntry = newListEntry)
                                ?: MediaDetailsQuery.MediaListEntry(
                                    __typename = "MediaDetailsQuery.MediaListEntry",
                                    startedAt = null,
                                    completedAt = null,
                                    id = newListEntry.id,
                                    mediaId = uiState.details.id,
                                    basicMediaListEntry = newListEntry,
                                )
                        } else null
                    )
                )
            }
        }
    }

    override fun changeNotificationAllowance(type: AiringNotificationType, value: Boolean) {
        mutableUiState.update { state ->
            if (!state.notificationAllowancesLoaded || state.notificationAllowancesSaving) {
                return@update state
            }
            val changed = when (type) {
                AiringNotificationType.START -> state.copy(allowStartNotifications = value)
                AiringNotificationType.AIRING -> state.copy(allowAiringNotifications = value)
                AiringNotificationType.END -> state.copy(allowEndNotifications = value)
            }
            changed.copy(
                notificationAllowancesDirty = changed.notificationAllowances() != notificationAllowanceBaseline,
            )
        }
    }

    override fun writeNotificationAllowanceToDatabase() {
        val state = mutableUiState.value
        if (!state.notificationAllowancesLoaded || !state.notificationAllowancesDirty ||
            state.notificationAllowancesSaving
        ) return
        // Freeze editing while the saved snapshot is in flight.
        mutableUiState.update { it.copy(notificationAllowancesSaving = true) }
        viewModelScope.launch {
            try {
                animeNotificationsRepository.upsertNotification(
                    animeId = arguments.id,
                    allowStartAiring = state.allowStartNotifications,
                    allowAiringEpisode = state.allowAiringNotifications,
                    allowFinishAiring = state.allowEndNotifications,
                    episodeCount = state.details?.basicMediaDetails?.episodes,
                )
                notificationAllowanceBaseline = state.notificationAllowances()
                mutableUiState.update {
                    it.copy(notificationAllowancesDirty = false, notificationAllowancesSaving = false)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableUiState.update {
                    it.copy(notificationAllowancesSaving = false, error = error.message,
                        errorId = if (error.message == null) R.string.unknown else null)
                }
            }
        }
    }

    private fun MediaDetailsUiState.notificationAllowances() =
        Triple(allowStartNotifications, allowAiringNotifications, allowEndNotifications)

    override fun toggleFavorite() {
        mutableUiState.value.details?.let { details ->
            viewModelScope.launch {
                favoriteRepository.toggleFavorite(
                    animeId = if (details.basicMediaDetails.type == MediaType.ANIME)
                        details.id else null,
                    mangaId = if (details.basicMediaDetails.type == MediaType.MANGA)
                        details.id else null,
                ).let { result ->
                    mutableUiState.update { state ->
                        if (result is DataResult.Success && result.data != null) {
                            val newDetails = state.details
                                ?.copy(isFavourite = !state.details.isFavourite)
                                ?.also {
                                    mediaRepository.updateMediaDetailsCache(it)
                                }
                            state.copy(
                                details = newDetails
                            )
                        } else {
                            state.copy(
                                error = (result as? DataResult.Error)?.message
                            )
                        }
                    }
                }
            }
        }
    }

    override fun fetchCharactersAndStaff() {
        mediaRepository.getMediaCharactersAndStaff(mediaId = arguments.id)
            .onEach { result ->
                if (result is DataResult.Success) {
                    mutableUiState.update { uiState ->
                        uiState.copy(
                            staff = result.data.staff.map { it.mediaStaff },
                            characters = result.data.characters.map { it.mediaCharacter }
                        )
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    override fun fetchRelationsAndRecommendations() {
        mediaRepository.getMediaRelationsAndRecommendations(mediaId = arguments.id)
            .onEach { result ->
                if (result is DataResult.Success) {
                    mutableUiState.update {
                        it.copy(
                            relationsAndRecommendations = result.data
                        )
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    override fun fetchStats() {
        viewModelScope.launch {
            mediaRepository.getMediaStats(mediaId = arguments.id)
                .collectLatest { result ->
                    if (result is DataResult.Success) {
                        mutableUiState.update { uiState ->
                            uiState.copy(
                                isSuccessStats = true,
                                mediaStatusDistribution = result.data?.stats?.statusDistribution
                                    ?.mapNotNull { it?.asStat() }?.toImmutableList()
                                    ?: persistentListOf(),
                                mediaScoreDistribution = result.data?.stats?.scoreDistribution
                                    ?.mapNotNull { it?.asStat() }?.toImmutableList()
                                    ?: persistentListOf(),
                                mediaRankings = result.data?.rankings?.filterNotNull().orEmpty()
                            )
                        }
                    }
                }

            mediaRepository.getMediaFollowing(mediaId = arguments.id, page = 1)
                .collectLatest { result ->
                    if (result is PagedResult.Success) {
                        mutableUiState.update { uiState ->
                            uiState.copy(following = result.list)
                        }
                    }
                }
        }
    }

    override fun fetchThreads() {
        mediaRepository.getMediaThreadsPage(mediaId = arguments.id, page = 1)
            .onEach { result ->
                mutableUiState.update { uiState ->
                    if (result is PagedResult.Success) {
                        uiState.copy(
                            isLoadingThreads = false,
                            threads = result.list
                        )
                    } else {
                        uiState.copy(
                            isLoadingThreads = result is PagedResult.Loading,
                        )
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    override fun fetchReviews() {
        mediaRepository.getMediaReviewsPage(mediaId = arguments.id, page = 1)
            .onEach { result ->
                mutableUiState.update { uiState ->
                    if (result is PagedResult.Success) {
                        uiState.copy(
                            isLoadingReviews = false,
                            reviews = result.list
                        )
                    } else {
                        uiState.copy(
                            isLoadingThreads = result is PagedResult.Loading,
                        )
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    override fun fetchActivity() {
        mediaRepository.getMediaActivityPage(mediaId = arguments.id, page = 1)
            .onEach { result ->
                mutableUiState.update { uiState ->
                    if (result is PagedResult.Success) {
                        uiState.copy(
                            isLoadingActivity = false,
                            activity = result.list
                        )
                    } else {
                        uiState.copy(
                            isLoadingActivity = result is PagedResult.Loading,
                        )
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    override fun showVoiceActorsSheet(character: MediaCharacter) {
        mutableUiState.update { uiState ->
            uiState.copy(
                selectedCharacterVoiceActors = character.voiceActors
                    ?.mapNotNull { it?.commonVoiceActor }
                    ?.toImmutableList(),
                showVoiceActorsSheet = true
            )
        }
    }

    override fun hideVoiceActorSheet() {
        mutableUiState.update { it.copy(showVoiceActorsSheet = false) }
    }

    override fun onVoteClick(
        recommendedMediaId: Int,
        recommendationId: Int,
        rating: RecommendationRating
    ) {
        if (!arguments.isLoggedIn) {
            mutableUiState.update { it.copy(errorId = R.string.not_logged_text) }
            return
        }

        val recommendations = mutableUiState.value.relationsAndRecommendations?.recommendations
        val targetNode =
            recommendations?.find { it.mediaRecommended.id == recommendationId } ?: return

        val previousUserRating = targetNode.mediaRecommended.userRating
        // if the new rating is the same as the old one remove the rating
        val newRating =
            if (previousUserRating == rating) RecommendationRating.NO_RATING else rating

        mediaRepository.saveRecommendation(
            mediaId = arguments.id, // base media id
            mediaRecommendationId = recommendedMediaId, // id of the media which gets recommended
            rating = newRating
        ).onEach { result ->
            if (result is DataResult.Success) {
                mutableUiState.update { state ->
                    val relAndRecs = state.relationsAndRecommendations ?: return@update state
                    val updatedRecs = relAndRecs.recommendations.map { node ->
                        if (node.mediaRecommended.id == recommendationId) {
                            node.copy(
                                mediaRecommended = node.mediaRecommended.copy(
                                    rating = result.data?.rating ?: node.mediaRecommended.rating,
                                    userRating = result.data?.userRating ?: newRating
                                )
                            )
                        } else node
                    }
                    state.copy(relationsAndRecommendations = relAndRecs.copy(recommendations = updatedRecs))
                }
            } else if (result is DataResult.Error) {
                mutableUiState.update { state ->
                    return@update state.copy(error = result.message)
                }
            }
        }.launchIn(viewModelScope)
    }

    override fun addRecommendation(media: MediaRecommended) {
        val newRecommendation = MediaRelationsAndRecommendationsQuery.Node(
            __typename = "MediaRelationsAndRecommendationsQuery.Node",
            id = media.id,
            mediaRecommended = media
        )

        mutableUiState.update { state ->
            val currentRelAndRecs = state.relationsAndRecommendations
            if (currentRelAndRecs != null) {
                val updatedRecs = listOf(newRecommendation) + currentRelAndRecs.recommendations
                    .filterNot { media.mediaRecommendation?.id == it.mediaRecommended.mediaRecommendation?.id }
                state.copy(relationsAndRecommendations = currentRelAndRecs.copy(recommendations = updatedRecs))
            } else {
                state
            }
        }
    }

    private suspend fun fetchAnimeThemes(idMal: Int) {
        mediaRepository.getAnimeThemes(idMal = idMal)?.let {
            mutableUiState.update { state ->
                state.copy(
                    openings = it.openingThemes.orEmpty(),
                    endings = it.endingThemes.orEmpty(),
                )
            }
        }
    }

    init {
        viewModelScope.launch {
            try {
                val saved = animeNotificationsRepository.getAnimeNotificationById(arguments.id)
                val baseline = Triple(
                    saved?.allowStartAiring ?: true,
                    saved?.allowNewEpisode ?: true,
                    saved?.allowFinishAiring ?: false,
                )
                notificationAllowanceBaseline = baseline
                mutableUiState.update { state ->
                    // Controls and event handler remain disabled until this snapshot is loaded.
                    if (state.notificationAllowancesDirty) state else state.copy(
                        notificationAllowancesLoaded = true,
                        allowStartNotifications = baseline.first,
                        allowAiringNotifications = baseline.second,
                        allowEndNotifications = baseline.third,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableUiState.update {
                    it.copy(error = error.message,
                        errorId = if (error.message == null) R.string.unknown else null)
                }
            }
        }

        defaultPreferencesRepository.userId
            .distinctUntilChanged()
            .flatMapLatest { accountId ->
                releasePresentationRepository.observeForMedia(
                    accountId = accountId?.toLong(),
                    mediaIds = setOf(arguments.id),
                )
            }
            .onEach { rows ->
                mutableUiState.update { it.copy(releasePresentations = rows[arguments.id].orEmpty()) }
            }
            .launchIn(viewModelScope)

        mutableUiState
            .mapNotNull { state ->
                state.details?.let { details ->
                    val request = if (details.basicMediaDetails.isAnime()) DetailMappingRequest(
                        mediaId = details.id,
                        titles = (setOfNotNull(details.title?.userPreferred, details.title?.romaji,
                            details.title?.english, details.title?.native) + details.synonyms.orEmpty().filterNotNull())
                            .map(String::trim).filter { it.isNotBlank() && it.length <= 512 }.take(64).toSet(),
                        format = details.basicMediaDetails.format?.name,
                        startYear = details.startDate?.fuzzyDate?.year,
                        episodeExtent = details.basicMediaDetails.episodes ?: details.nextAiringEpisode?.episode,
                        malId = details.idMal,
                    ) else null
                    details.id to request
                }
            }
            .distinctUntilChanged()
            .flatMapLatest { (mediaId, request) ->
                val progress = mutableUiState.mapNotNull { state ->
                    state.details?.takeIf { it.id == mediaId }?.let {
                        (it.mediaListEntry?.basicMediaListEntry?.progress ?: -1) to it.watchReleaseBasis()
                    }
                }
                progress.observeNavigationAfterDetailMapping(
                    mediaId = mediaId,
                    request = request,
                    ensureDetailMapping = { detailRequest ->
                        matchingManagementRepository.ensureDetailMapping(detailRequest)
                    },
                    observe = { id, input -> providerNavigationProductRepository.observe(id, input.first, input.second) },
                )
            }
            .onEach { productState ->
                mutableUiState.update { state ->
                    state.copy(extensionNavigation = productState)
                }
            }
            .catch { error ->
                if (error is CancellationException) throw error
                mutableUiState.update { state ->
                    state.copy(
                        extensionNavigation = state.extensionNavigation.copy(
                            loading = false,
                            failure = NavigationUnavailableReason.RELEASE_SOURCE_UNAVAILABLE,
                        )
                    )
                }
            }
            .launchIn(viewModelScope)

        defaultPreferencesRepository.coloredMedia
            .onEach { value ->
                mutableUiState.update { it.copy(coloredMedia = value) }
            }
            .launchIn(viewModelScope)

        mediaRepository.getMediaDetails(mediaId = arguments.id)
            .onEach { result ->
                mutableUiState.updateAndGet {
                    if (result is DataResult.Success) {
                        it.copy(
                            isLoading = false,
                            details = result.data
                        )
                    } else {
                        result.toUiState()
                    }
                }.also {
                    it.details?.idMal?.let { idMal ->
                        if (it.details.basicMediaDetails.type == MediaType.ANIME)
                            fetchAnimeThemes(idMal)
                    }
                }
            }
            .launchIn(viewModelScope)

        defaultPreferencesRepository.translatorApp
            .onEach { value ->
                mutableUiState.update { it.copy(translatorApp = value) }
            }
            .launchIn(viewModelScope)

        defaultPreferencesRepository.isNotificationsEnabled
            .onEach { value ->
                mutableUiState.update { it.copy(notificationsEnabled = value) }
            }
            .launchIn(viewModelScope)

        mutableUiState
            .mapNotNull { it.details?.basicMediaDetails?.type }
            .distinctUntilChanged()
            .onEach { mediaType ->
                customLinksRepository.getAllCustomLinks(mediaType)
                    .collectLatest { value ->
                        mutableUiState.update { it.copy(customLinks = value) }
                    }
            }
            .launchIn(viewModelScope)
    }
}

/** Only Anime metadata supplies a released-episode baseline, never manga chapter totals. */
private fun MediaDetailsQuery.Media.watchReleaseBasis(): AniListReleaseBasis? =
    if (!basicMediaDetails.isAnime()) null else AniListReleaseBasis(
        status = status?.name,
        totalEpisodes = basicMediaDetails.episodes,
        nextEpisode = nextAiringEpisode?.episode,
        nextAiringAt = nextAiringEpisode?.airingAt?.toLong(),
    )
private const val RELATIONS_TIMEOUT_MILLIS = 5_000L
