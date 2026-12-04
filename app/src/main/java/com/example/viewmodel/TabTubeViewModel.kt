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
    val errorMessage: String? = null,
    val selectedVideo: VideoItem? = null,
    val shorts: List<VideoItem> = emptyList(),
    val activeShortsTopic: String = "For You",
    val isLoadingShorts: Boolean = false,
    val shortsError: String? = null,
    val backendUrl: String = "",
    val showSettingsDialog: Boolean = false,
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
    private var shortsJob: Job? = null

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
        val state = _uiState.value
        val term = if (state.query.isNotBlank()) {
            state.query.trim()
        } else {
            CATEGORIES.firstOrNull { it.first == state.activeCategory }?.second ?: "trending videos"
        }
        executeSearch(term)
    }

    fun selectShortsTopic(topic: String) {
        _uiState.update { it.copy(activeShortsTopic = topic) }
        loadShorts(topic)
    }

    fun retryShorts() {
        loadShorts(_uiState.value.activeShortsTopic)
    }

    private fun loadShorts(topic: String) {
        shortsJob?.cancel()
        shortsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingShorts = true, shortsError = null) }
            try {
                val results = repository.fetchShorts(topic, _uiState.value.backendUrl)
                _uiState.update {
                    it.copy(
                        shorts = results,
                        isLoadingShorts = false,
                        shortsError = if (results.isEmpty()) "No Shorts found for \"$topic\"" else null,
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
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val results = repository.searchVideos(searchTerm, _uiState.value.backendUrl)
                _uiState.update {
                    it.copy(
                        videos = results,
                        isLoading = false,
                        errorMessage = if (results.isEmpty()) "No videos found for \"$searchTerm\"" else null,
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

    fun openSettings() {
        _uiState.update { it.copy(showSettingsDialog = true, releaseCheckStatus = null) }
    }

    fun dismissSettings() {
        _uiState.update { it.copy(showSettingsDialog = false) }
    }

    fun saveBackendUrl(rawUrl: String) {
        val cleaned = rawUrl.trim().trimEnd('/')
        prefs.edit().putString(KEY_BACKEND_URL, cleaned).apply()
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
