package com.example.ui

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.data.ResolvedStream
import com.example.data.VideoItem
import java.net.URLEncoder

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PlayerScreen(
    video: VideoItem,
    upNext: List<VideoItem>,
    isLoadingMoreUpNext: Boolean,
    backendUrl: String,
    isUsingCustomBackend: Boolean,
    authGeneration: Int,
    onResolveStream: suspend (String) -> ResolvedStream?,
    onSelectVideo: (VideoItem) -> Unit,
    onLoadMoreUpNext: () -> Unit,
    onOpenSignIn: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
) {
    var pageTitle by remember(video.id) { mutableStateOf(video.title) }
    var loadProgress by remember(video.id) { mutableIntStateOf(10) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val watchUrl = remember(video.id, video.duration) {
        val encoded = URLEncoder.encode(video.id, "UTF-8")
        if (video.duration.equals("SHORTS", ignoreCase = true)) {
            "https://m.youtube.com/shorts/$encoded"
        } else {
            "https://m.youtube.com/watch?v=$encoded"
        }
    }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                loadUrl("about:blank")
                destroy()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Slim YouTube-Dark Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("player_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                text = pageTitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
            )
            IconButton(
                onClick = { webViewRef?.reload() },
                modifier = Modifier.testTag("player_reload_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.action_retry),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        }

        if (loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
            )
        }

        // Pure YouTube Mobile WebView Player (Portrait-First)
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(AndroidColor.BLACK)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.userAgentString =
                        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

                    val wv = this
                    CookieManager.getInstance().apply {
                        setAcceptCookie(true)
                        setAcceptThirdPartyCookies(wv, true)
                        val existing = getCookie("https://m.youtube.com")
                        if (existing == null || !existing.contains("PREF=")) {
                            setCookie("https://m.youtube.com", "PREF=f6=40000&hl=en; domain=.youtube.com; path=/")
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            loadProgress = newProgress
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            val clean = title?.replace(" - YouTube", "")?.trim().orEmpty()
                            if (clean.isNotEmpty() && !clean.equals("YouTube", ignoreCase = true)) {
                                pageTitle = clean
                            }
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        @Deprecated("Deprecated in Java")
                        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                            val lower = url?.lowercase().orEmpty()
                            if (lower.startsWith("intent://") || lower.startsWith("vnd.youtube:") || lower.startsWith("youtube://")) {
                                return true
                            }
                            return !(lower.startsWith("http://") || lower.startsWith("https://"))
                        }
                    }

                    loadUrl(watchUrl)
                    webViewRef = this
                }
            },
            update = { view ->
                if (view.tag != watchUrl) {
                    view.tag = watchUrl
                    view.loadUrl(watchUrl)
                }
            },
        )
    }
}
