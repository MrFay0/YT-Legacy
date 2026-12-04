package com.example.ui

import android.media.MediaPlayer
import android.net.Uri
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwipeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.example.R
import com.example.data.ResolvedStream
import com.example.data.VideoItem
import com.example.viewmodel.TabTubeUiState
import com.example.viewmodel.TabTubeViewModel
import java.net.URLEncoder

@Composable
fun ShortsScreen(
    uiState: TabTubeUiState,
    onResolveStream: suspend (String) -> ResolvedStream?,
    onSelectTopic: (String) -> Unit,
    onLoadMore: () -> Unit,
    onOpenSignIn: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding(),
    ) {
        // Shorts Header + Topic Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Bolt,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.nav_shorts),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onRetry,
                modifier = Modifier.testTag("shorts_refresh_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.action_retry),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(bottom = 8.dp),
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(TabTubeViewModel.SHORTS_TOPICS) { topic ->
                val selected = uiState.activeShortsTopic == topic
                FilterChip(
                    selected = selected,
                    onClick = { onSelectTopic(topic) },
                    label = {
                        Text(
                            text = topic,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = Color.White,
                        containerColor = MaterialTheme.colorScheme.background,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = MaterialTheme.colorScheme.outline,
                        selectedBorderColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.testTag("shorts_topic_${topic.lowercase()}"),
                )
            }
        }

        // Full-Height Infinite Vertical Swipe Pager
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            when {
                uiState.isLoadingShorts -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = stringResource(R.string.shorts_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                uiState.shortsError != null && uiState.shorts.isEmpty() -> {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = uiState.shortsError,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Button(
                                onClick = onRetry,
                                modifier = Modifier.testTag("shorts_retry_button"),
                            ) {
                                Text(stringResource(R.string.action_retry))
                            }
                        }
                    }
                }

                uiState.shorts.isNotEmpty() -> {
                    val pagerState = rememberPagerState(
                        initialPage = 0,
                        pageCount = { uiState.shorts.size },
                    )

                    // Trigger infinite pagination automatically as user nears the end of loaded Shorts.
                    LaunchedEffect(pagerState.currentPage, uiState.shorts.size) {
                        if (pagerState.currentPage >= uiState.shorts.size - 4) {
                            onLoadMore()
                        }
                    }

                    VerticalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("shorts_pager"),
                        beyondViewportPageCount = 0,
                    ) { page ->
                        val shortItem = uiState.shorts[page]
                        val isCurrentPage = pagerState.settledPage == page
                        ShortReelPage(
                            shortItem = shortItem,
                            indexLabel = "#${page + 1}",
                            isActive = isCurrentPage,
                            backendUrl = uiState.backendUrl,
                            isUsingCustomBackend = uiState.isUsingCustomBackend,
                            authGeneration = uiState.authGeneration,
                            onResolveStream = onResolveStream,
                            onOpenSignIn = onOpenSignIn,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortReelPage(
    shortItem: VideoItem,
    indexLabel: String,
    isActive: Boolean,
    backendUrl: String,
    isUsingCustomBackend: Boolean,
    authGeneration: Int,
    onResolveStream: suspend (String) -> ResolvedStream?,
    onOpenSignIn: () -> Unit,
) {
    var retryNonce by remember(shortItem.id) { mutableIntStateOf(0) }
    var isResolving by remember(shortItem.id, isActive, authGeneration, retryNonce) {
        mutableStateOf(isActive && !isUsingCustomBackend)
    }
    var resolvedStream by remember(shortItem.id, authGeneration, retryNonce) {
        mutableStateOf<ResolvedStream?>(null)
    }
    var playbackFailed by remember(shortItem.id, authGeneration, retryNonce) {
        mutableStateOf(false)
    }

    LaunchedEffect(shortItem.id, isActive, isUsingCustomBackend, authGeneration, retryNonce) {
        if (isActive && !isUsingCustomBackend && resolvedStream == null) {
            isResolving = true
            playbackFailed = false
            resolvedStream = onResolveStream(shortItem.id)
            isResolving = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        when {
            !isActive -> {
                AsyncImage(
                    model = shortItem.thumbnailUrl,
                    contentDescription = stringResource(R.string.cd_thumbnail),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            isUsingCustomBackend -> {
                key(shortItem.id, backendUrl, retryNonce) {
                    NativeLoopingShortVideoView(
                        streamUrl = "${backendUrl.trimEnd('/')}/stream?id=${URLEncoder.encode(shortItem.id, "UTF-8")}",
                        headers = emptyMap(),
                        onPlaybackFailed = { playbackFailed = true },
                    )
                }
            }

            isResolving -> {
                AsyncImage(
                    model = shortItem.thumbnailUrl,
                    contentDescription = stringResource(R.string.cd_thumbnail),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(38.dp),
                )
            }

            !playbackFailed && resolvedStream != null -> {
                val stream = resolvedStream!!
                key(shortItem.id, stream.url, retryNonce) {
                    NativeLoopingShortVideoView(
                        streamUrl = stream.url,
                        headers = stream.headers,
                        onPlaybackFailed = { playbackFailed = true },
                    )
                }
            }

            else -> {
                AsyncImage(
                    model = shortItem.thumbnailUrl,
                    contentDescription = stringResource(R.string.cd_thumbnail),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.72f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = "YouTube blocked this cloud preview IP",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "Sign in once to unlock Shorts playback, or swipe to try another Short.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.78f),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = onOpenSignIn,
                                modifier = Modifier.testTag("short_signin_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Login,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sign In")
                            }
                            OutlinedButton(
                                onClick = { retryNonce += 1 },
                                modifier = Modifier.testTag("short_retry_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry")
                            }
                        }
                    }
                }
            }
        }

        // Top right badge
        Surface(
            color = Color.Black.copy(alpha = 0.65f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
        ) {
            Text(
                text = indexLabel,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }

        // Bottom Gradient Metadata HUD
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.78f),
                            Color.Black.copy(alpha = 0.92f),
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = "SHORTS",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = buildString {
                        append(shortItem.channel)
                        if (shortItem.views.isNotBlank()) {
                            append(" • ")
                            append(shortItem.views)
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Text(
                text = shortItem.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.SwipeUp,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.shorts_swipe_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.65f),
                )
            }
        }
    }
}

@Composable
private fun NativeLoopingShortVideoView(
    streamUrl: String,
    headers: Map<String, String>,
    onPlaybackFailed: (() -> Unit)?,
) {
    var isBuffering by remember { mutableStateOf(true) }
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }

    LaunchedEffect(streamUrl, isBuffering) {
        if (isBuffering) {
            kotlinx.coroutines.delay(22_000L)
            if (isBuffering) {
                isBuffering = false
                onPlaybackFailed?.invoke()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { videoViewRef?.stopPlayback() }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                VideoView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setOnPreparedListener { mp ->
                        isBuffering = false
                        mp.isLooping = true
                        mp.setOnInfoListener { _, what, _ ->
                            when (what) {
                                MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                                    isBuffering = true
                                    true
                                }

                                MediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                                    isBuffering = false
                                    true
                                }

                                else -> false
                            }
                        }
                        start()
                    }
                    setOnErrorListener { _, _, _ ->
                        isBuffering = false
                        onPlaybackFailed?.invoke()
                        true
                    }
                    if (headers.isNotEmpty()) {
                        setVideoURI(Uri.parse(streamUrl), headers)
                    } else {
                        setVideoURI(Uri.parse(streamUrl))
                    }
                    videoViewRef = this
                }
            },
        )
        if (isBuffering) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}
