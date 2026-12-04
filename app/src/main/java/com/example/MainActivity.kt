package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.PlayerScreen
import com.example.ui.TabTubeScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.TabTubeViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            MyApplicationTheme {
                val viewModel: TabTubeViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                val selectedVideo = uiState.selectedVideo
                if (selectedVideo != null) {
                    PlayerScreen(
                        video = selectedVideo,
                        upNext = uiState.videos,
                        backendUrl = uiState.backendUrl,
                        isUsingCustomBackend = uiState.isUsingCustomBackend,
                        onSelectVideo = viewModel::selectVideo,
                        onClose = viewModel::closePlayer,
                    )
                } else {
                    TabTubeScreen(
                        uiState = uiState,
                        onQueryChanged = viewModel::onQueryChanged,
                        onSubmitSearch = viewModel::submitSearch,
                        onSelectCategory = viewModel::selectCategory,
                        onSelectVideo = viewModel::selectVideo,
                        onRetry = viewModel::retrySearch,
                        onOpenSettings = viewModel::openSettings,
                        onDismissSettings = viewModel::dismissSettings,
                        onSaveBackendUrl = viewModel::saveBackendUrl,
                        onCheckRelease = viewModel::checkGitHubRelease,
                    )
                }
            }
        }
    }
}
