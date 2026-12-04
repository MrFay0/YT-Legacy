package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.PlayerScreen
import com.example.ui.ShortsScreen
import com.example.ui.TabTubeScreen
import com.example.ui.YouTubeSignInScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.AppTab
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

                when {
                    uiState.showSignInScreen -> {
                        YouTubeSignInScreen(
                            onFinished = viewModel::closeSignIn,
                        )
                    }

                    uiState.selectedVideo != null -> {
                        PlayerScreen(
                            video = uiState.selectedVideo!!,
                            upNext = uiState.videos,
                            isLoadingMoreUpNext = uiState.isLoadingMoreVideos,
                            backendUrl = uiState.backendUrl,
                            isUsingCustomBackend = uiState.isUsingCustomBackend,
                            authGeneration = uiState.authGeneration,
                            onResolveStream = viewModel::resolveDirectStream,
                            onSelectVideo = viewModel::selectVideo,
                            onLoadMoreUpNext = viewModel::loadMoreVideos,
                            onOpenSignIn = viewModel::openSignIn,
                            onOpenSettings = {
                                viewModel.closePlayer()
                                viewModel.openSettings()
                            },
                            onClose = viewModel::closePlayer,
                        )
                    }

                    else -> {
                        Scaffold(
                            modifier = Modifier.fillMaxSize(),
                            containerColor = MaterialTheme.colorScheme.background,
                            contentWindowInsets = WindowInsets(0, 0, 0, 0),
                            bottomBar = {
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    windowInsets = WindowInsets.navigationBars,
                                ) {
                                    NavigationBarItem(
                                        selected = uiState.activeTab == AppTab.HOME,
                                        onClick = { viewModel.selectTab(AppTab.HOME) },
                                        icon = {
                                            Icon(
                                                imageVector = if (uiState.activeTab == AppTab.HOME) {
                                                    Icons.Filled.Home
                                                } else {
                                                    Icons.Outlined.Home
                                                },
                                                contentDescription = stringResource(R.string.nav_videos),
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_videos)) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                        modifier = Modifier.testTag("nav_tab_videos"),
                                    )

                                    NavigationBarItem(
                                        selected = uiState.activeTab == AppTab.SHORTS,
                                        onClick = { viewModel.selectTab(AppTab.SHORTS) },
                                        icon = {
                                            Icon(
                                                imageVector = if (uiState.activeTab == AppTab.SHORTS) {
                                                    Icons.Filled.Bolt
                                                } else {
                                                    Icons.Outlined.Bolt
                                                },
                                                contentDescription = stringResource(R.string.nav_shorts),
                                            )
                                        },
                                        label = { Text(stringResource(R.string.nav_shorts)) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                        modifier = Modifier.testTag("nav_tab_shorts"),
                                    )
                                }
                            },
                        ) { innerPadding ->
                            when (uiState.activeTab) {
                                AppTab.HOME -> {
                                    TabTubeScreen(
                                        uiState = uiState,
                                        onQueryChanged = viewModel::onQueryChanged,
                                        onSubmitSearch = viewModel::submitSearch,
                                        onSelectCategory = viewModel::selectCategory,
                                        onSelectVideo = viewModel::selectVideo,
                                        onLoadMore = viewModel::loadMoreVideos,
                                        onRetry = viewModel::retrySearch,
                                        onOpenSignIn = viewModel::openSignIn,
                                        onOpenSettings = viewModel::openSettings,
                                        onDismissSettings = viewModel::dismissSettings,
                                        onSaveBackendUrl = viewModel::saveBackendUrl,
                                        onCheckRelease = viewModel::checkGitHubRelease,
                                        modifier = Modifier.padding(innerPadding),
                                    )
                                }

                                AppTab.SHORTS -> {
                                    ShortsScreen(
                                        uiState = uiState,
                                        onResolveStream = viewModel::resolveDirectStream,
                                        onSelectTopic = viewModel::selectShortsTopic,
                                        onLoadMore = viewModel::loadMoreShorts,
                                        onOpenSignIn = viewModel::openSignIn,
                                        onRetry = viewModel::retryShorts,
                                        modifier = Modifier.padding(innerPadding),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
