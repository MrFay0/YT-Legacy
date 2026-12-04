package com.example.viewmodel

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.VideoItem
import com.example.data.YouTubeRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppTab {
    HOME,
    SHORTS,
}

data class TabTubeUiState(
    val activeTab: AppTab = AppTab.HOME,
    val query: String = "",
    val activeCategory: String = "Trending",
    val videos: List<VideoItem> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingMoreVideos: Boolean = false,
    val errorMessage: String? = null,
    val selectedVideo: VideoItem? = null,
    val shorts: List<VideoItem> = emptyList(),
    val activeShortsTopic: String = "For You",
    val isLoadingShorts: Boolean = false,
    val isLoadingMoreShorts: Boolean = false,
    val shortsError: String? = null,
    val backendUrl: String = "",
    val showSettingsDialog: Boolean = false,
    val showSignInScreen: Boolean = false,
    val authGeneration: Int = 0,
    val releaseCheckStatus: String? = null,
    val isCheckingRelease: Boolean = false,
) {
    val isUsingCustomBackend: Boolean
        get() = backendUrl.startsWith("http://") || backendUrl.startsWith("https://")
}

class TabTubeViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val PREFS_NAME = "tabtube_preview_prefs"
        private const val KEY_BACKEND_URL = "backend_url"
        const val GITHUB_OWNER = "MrFay0"
        const val GITHUB_REPO = "YT-Legacy"

        val CATEGORIES = listOf(
            "Trending" to "trending videos 2026",
            "Music" to "official music videos",
            "Tech" to "retro android tech review",
            "Gaming" to "gaming highlights",
            "Nature 4K" to "4k nature documentary",
            "Science" to "space science explained",
        )

        val SHORTS_TOPICS = listOf(
            "For You",
            "Funny",
            "Tech",
            "Music",
            "Gaming",
            "Animals",
        )
    }

    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val repository = YouTubeRepository()
    private var searchJob: Job? = null
    private var loadMoreVideosJob: Job? = null
    private var shortsJob: Job? = null
    private var loadMoreShortsJob: Job? = null

    private var currentVideoSearchTerm: String = "trending videos 2026"
    private var videosContinuationToken: String? = null
    private var videosPageIndex: Int = 0

    private var shortsContinuationToken: String? = null
    private var shortsPageIndex: Int = 0

    private val _uiState = MutableStateFlow(
        TabTubeUiState(
            backendUrl = prefs.getString(KEY_BACKEND_URL, "").orEmpty().trim()
        )
    )
    val uiState: StateFlow<TabTubeUiState> = _uiState.asStateFlow()

    init {
        selectCategory("Trending")
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(activeTab = tab, selectedVideo = null) }
        if (tab == AppTab.SHORTS && _uiState.value.shorts.isEmpty() && !_uiState.value.isLoadingShorts) {
            loadShorts(_uiState.value.activeShortsTopic)
        }
    }

    fun onQueryChanged(newQuery: String) {
        _uiState.update { it.copy(query = newQuery) }
    }

    fun selectCategory(categoryLabel: String) {
        val searchTerm = CATEGORIES.firstOrNull { it.first == categoryLabel }?.second ?: categoryLabel
        _uiState.update { it.copy(activeCategory = categoryLabel, query = "") }
        executeSearch(searchTerm)
    }

    fun submitSearch() {
        val trimmed = _uiState.value.query.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { it.copy(activeCategory = "") }
        executeSearch(trimmed)
    }

    fun retrySearch() {
        executeSearch(currentVideoSearchTerm)
    }

    fun loadMoreVideos() {
        if (_uiState.value.isLoading || _uiState.value.isLoadingMoreVideos) return
        loadMoreVideosJob?.cancel()
        loadMoreVideosJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreVideos = true) }
            try {
                videosPageIndex += 1
                val paged = repository.searchVideos(
                    query = currentVideoSearchTerm,
                    backendUrl = _uiState.value.backendUrl,
                    continuationToken = videosContinuationToken,
                    pageIndex = videosPageIndex,
                )
                videosContinuationToken = paged.continuationToken
                _uiState.update { state ->
                    val existingIds = state.videos.mapTo(HashSet()) { it.id }
                    val uniqueNew = paged.items.filter { existingIds.add(it.id) }
                    state.copy(
                        videos = state.videos + uniqueNew,
                        isLoadingMoreVideos = false,
                    )
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoadingMoreVideos = false) }
            }
        }
    }

    fun selectShortsTopic(topic: String) {
        _uiState.update { it.copy(activeShortsTopic = topic) }
        loadShorts(topic)
    }

    fun retryShorts() {
        loadShorts(_uiState.value.activeShortsTopic)
    }

    fun loadMoreShorts() {
        if (_uiState.value.isLoadingShorts || _uiState.value.isLoadingMoreShorts) return
        loadMoreShortsJob?.cancel()
        loadMoreShortsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreShorts = true) }
            try {
                shortsPageIndex += 1
                val paged = repository.fetchShorts(
                    topic = _uiState.value.activeShortsTopic,
                    backendUrl = _uiState.value.backendUrl,
                    continuationToken = shortsContinuationToken,
                    pageIndex = shortsPageIndex,
                )
                shortsContinuationToken = paged.continuationToken
                _uiState.update { state ->
                    val existingIds = state.shorts.mapTo(HashSet()) { it.id }
                    val uniqueNew = paged.items.filter { existingIds.add(it.id) }
                    state.copy(
                        shorts = state.shorts + uniqueNew,
                        isLoadingMoreShorts = false,
                    )
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoadingMoreShorts = false) }
            }
        }
    }

    private fun loadShorts(topic: String) {
        shortsJob?.cancel()
        loadMoreShortsJob?.cancel()
        shortsContinuationToken = null
        shortsPageIndex = 0
        shortsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingShorts = true, isLoadingMoreShorts = false, shortsError = null) }
            try {
                val paged = repository.fetchShorts(
                    topic = topic,
                    backendUrl = _uiState.value.backendUrl,
                    continuationToken = null,
                    pageIndex = 0,
                )
                shortsContinuationToken = paged.continuationToken
                _uiState.update {
                    it.copy(
                        shorts = paged.items,
                        isLoadingShorts = false,
                        shortsError = if (paged.items.isEmpty()) "No Shorts found for \"$topic\"" else null,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingShorts = false,
                        shortsError = e.message ?: "Unable to load Shorts right now.",
                    )
                }
            }
        }
    }

    private fun executeSearch(searchTerm: String) {
        searchJob?.cancel()
        loadMoreVideosJob?.cancel()
        currentVideoSearchTerm = searchTerm
        videosContinuationToken = null
        videosPageIndex = 0
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, isLoadingMoreVideos = false, errorMessage = null) }
            try {
                val paged = repository.searchVideos(
                    query = searchTerm,
                    backendUrl = _uiState.value.backendUrl,
                    continuationToken = null,
                    pageIndex = 0,
                )
                videosContinuationToken = paged.continuationToken
                _uiState.update {
                    it.copy(
                        videos = paged.items,
                        isLoading = false,
                        errorMessage = if (paged.items.isEmpty()) "No videos found for \"$searchTerm\"" else null,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Unable to reach YouTube. Check internet or backend URL.",
                    )
                }
            }
        }
    }

    fun selectVideo(video: VideoItem) {
        _uiState.update { it.copy(selectedVideo = video) }
    }

    suspend fun resolveDirectStream(videoId: String) = repository.resolveDirectStream(videoId)

    fun closePlayer() {
        _uiState.update { it.copy(selectedVideo = null) }
    }

    fun openSignIn() {
        _uiState.update { it.copy(showSignInScreen = true, showSettingsDialog = false) }
    }

    fun closeSignIn() {
        repository.clearStreamCache()
        _uiState.update {
            it.copy(
                showSignInScreen = false,
                authGeneration = it.authGeneration + 1,
            )
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettingsDialog = true, releaseCheckStatus = null) }
    }

    fun dismissSettings() {
        _uiState.update { it.copy(showSettingsDialog = false) }
    }

    fun saveBackendUrl(rawUrl: String) {
        val cleaned = rawUrl.trim().trimEnd('/')
        prefs.edit().putString(KEY_BACKEND_URL, cleaned).apply()
        repository.clearStreamCache()
        _uiState.update { it.copy(backendUrl = cleaned, showSettingsDialog = false) }
        if (_uiState.value.activeTab == AppTab.SHORTS) {
            retryShorts()
        } else {
            retrySearch()
        }
    }

    fun checkGitHubRelease() {
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingRelease = true, releaseCheckStatus = null) }
            try {
                val release = repository.fetchLatestGitHubRelease(GITHUB_OWNER, GITHUB_REPO)
                val apkNote = if (release.apkUrl != null) "APK attached" else "No APK asset found"
                _uiState.update {
                    it.copy(
                        isCheckingRelease = false,
                        releaseCheckStatus = "Latest: ${release.tagName} ($apkNote)",
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isCheckingRelease = false,
                        releaseCheckStatus = e.message ?: "Failed to reach GitHub Releases",
                    )
                }
            }
        }
    }
}
