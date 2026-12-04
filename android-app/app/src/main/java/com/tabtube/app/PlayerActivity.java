package com.tabtube.app;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fullscreen player tuned for Samsung Galaxy Tab 2 (Android 4.1.2 / API 16) and modern Android.
 *
 * 3-Tier Playback Strategy:
 *   Tier 1: Direct YouTube InnerTube API from the device's residential IP with fresh visitorData
 *           (ANDROID_VR 1.65.10, TVHTML5_SIMPLY_EMBEDDED_PLAYER, WEB_EMBEDDED_PLAYER, IOS 20.10.4)
 *           -> Hardware-accelerated native VideoView H.264 MP4 playback.
 *   Tier 2: User's Render backend proxy (/resolve -> /stream) with parallel relay racing.
 *   Tier 3: Built-in fullscreen WebView YouTube embed player (guaranteed playback on real devices).
 */
public final class PlayerActivity extends Activity {

    public static final String EXTRA_VIDEO_ID = "extra_video_id";
    public static final String EXTRA_VIDEO_TITLE = "extra_video_title";
    public static final String EXTRA_BACKEND_URL = "extra_backend_url";
    public static final String EXTRA_IS_SHORT = "extra_is_short";

    private static final long PLAYBACK_WATCHDOG_MS = 20000L;

    private static final String ANDROID_VR_UA =
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
    private static final String IOS_UA =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
    private static final String CHROME_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";
    private static final String CHROME_DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    private static volatile String sCachedVisitorData = null;

    private VideoView videoView;
    private WebView webView;
    private View loadingContainer;
    private TextView loadingStatusText;
    private View errorContainer;
    private TextView errorDetailText;
    private TextView titleText;
    private Button webToggleButton;

    private LocalStreamProxy localStreamProxy;
    private ExecutorService resolveExecutor;
    private Handler mainHandler;
    private Runnable watchdogRunnable;

    private String videoId;
    private String backendUrl;
    private boolean isShort;
    private int savedPositionMs = 0;
    private boolean isPrepared = false;
    private boolean inWebMode = false;
    private boolean usingBackendFallback = false;
    private boolean triedProxyFallback = false;
    private String currentStreamUrl;
    private Map<String, String> currentStreamHeaders;
    private int attemptCounter = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);

        mainHandler = new Handler(Looper.getMainLooper());
        resolveExecutor = Executors.newSingleThreadExecutor();

        videoView = (VideoView) findViewById(R.id.video_view);
        webView = (WebView) findViewById(R.id.player_webview);
        loadingContainer = findViewById(R.id.player_loading_container);
        loadingStatusText = (TextView) findViewById(R.id.tv_player_loading_status);
        errorContainer = findViewById(R.id.player_error_container);
        errorDetailText = (TextView) findViewById(R.id.tv_player_error_detail);
        titleText = (TextView) findViewById(R.id.tv_player_title);
        webToggleButton = (Button) findViewById(R.id.btn_player_web);

        Button backTop = (Button) findViewById(R.id.btn_player_back);
        Button retryTop = (Button) findViewById(R.id.btn_player_retry_top);
        Button errorWeb = (Button) findViewById(R.id.btn_player_error_web);
        Button errorRetry = (Button) findViewById(R.id.btn_player_error_retry);
        Button errorBack = (Button) findViewById(R.id.btn_player_error_back);

        View.OnClickListener backClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        };
        View.OnClickListener retryClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                inWebMode = false;
                usingBackendFallback = false;
                triedProxyFallback = false;
                resolveAndStartPlayback();
            }
        };
        View.OnClickListener webClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (inWebMode) {
                    inWebMode = false;
                    usingBackendFallback = false;
                    triedProxyFallback = false;
                    resolveAndStartPlayback();
                } else {
                    startWebViewPlayer();
                }
            }
        };

        backTop.setOnClickListener(backClick);
        errorBack.setOnClickListener(backClick);
        retryTop.setOnClickListener(retryClick);
        errorRetry.setOnClickListener(retryClick);
        webToggleButton.setOnClickListener(webClick);
        errorWeb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startWebViewPlayer();
            }
        });

        videoId = getIntent().getStringExtra(EXTRA_VIDEO_ID);
        String videoTitle = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
        backendUrl = getIntent().getStringExtra(EXTRA_BACKEND_URL);
        isShort = getIntent().getBooleanExtra(EXTRA_IS_SHORT, false);

        if (videoTitle != null && videoTitle.trim().length() > 0) {
            titleText.setText(videoTitle.trim());
        } else {
            titleText.setText(R.string.app_name);
        }

        if (videoId == null || videoId.trim().length() == 0) {
            Toast.makeText(this, R.string.error_invalid_stream, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        videoId = videoId.trim();
        if (backendUrl != null) {
            backendUrl = backendUrl.trim();
            while (backendUrl.endsWith("/")) {
                backendUrl = backendUrl.substring(0, backendUrl.length() - 1);
            }
        } else {
            backendUrl = MainActivity.DEFAULT_BACKEND_URL;
        }

        if (savedInstanceState != null) {
            savedPositionMs = savedInstanceState.getInt("saved_position_ms", 0);
        }

        configureWebView();

        final MediaController mediaController = new MediaController(this);
        mediaController.setAnchorView(videoView);
        videoView.setMediaController(mediaController);

        videoView.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                isPrepared = true;
                cancelWatchdog();
                loadingContainer.setVisibility(View.GONE);
                errorContainer.setVisibility(View.GONE);
                if (isShort) {
                    mp.setLooping(true);
                }

                // API 16 note: VideoView.setOnInfoListener requires API 17, so attach on MediaPlayer directly.
                mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                    @Override
                    public boolean onInfo(MediaPlayer mediaPlayer, int what, int extra) {
                        if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                            loadingStatusText.setText(R.string.player_buffering);
                            loadingContainer.setVisibility(View.VISIBLE);
                            return true;
                        } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                            loadingContainer.setVisibility(View.GONE);
                            return true;
                        }
                        return false;
                    }
                });

                if (savedPositionMs > 0) {
                    videoView.seekTo(savedPositionMs);
                }
                videoView.start();
            }
        });

        videoView.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                loadingContainer.setVisibility(View.GONE);
            }
        });

        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                cancelWatchdog();
                if (!triedProxyFallback && Build.VERSION.SDK_INT >= 21 && currentStreamUrl != null) {
                    triedProxyFallback = true;
                    beginVideoViewStream(currentStreamUrl, currentStreamHeaders, true);
                    return true;
                }
                if (!usingBackendFallback && backendUrl != null && backendUrl.startsWith("http")) {
                    usingBackendFallback = true;
                    triedProxyFallback = false;
                    resolveViaBackendOnly();
                    return true;
                }
                // Automatic seamless fallback to built-in WebView player so video plays immediately!
                startWebViewPlayer();
                return true;
            }
        });

        resolveAndStartPlayback();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        webView.setBackgroundColor(Color.BLACK);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setUserAgentString(CHROME_MOBILE_UA);
        applyModernWebViewSettings(settings);

        try {
            CookieManager.getInstance().setAcceptCookie(true);
            acceptThirdPartyCookiesCompat(webView);
        } catch (Exception ignored) {
        }

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (inWebMode) {
                    loadingContainer.setVisibility(View.GONE);
                }
            }
        });
    }

    @TargetApi(21)
    private void applyModernWebViewSettings(WebSettings settings) {
        if (Build.VERSION.SDK_INT >= 17) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        if (Build.VERSION.SDK_INT >= 21) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
    }

    @TargetApi(21)
    private void acceptThirdPartyCookiesCompat(WebView wv) {
        if (Build.VERSION.SDK_INT >= 21) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        }
    }

    private void startWebViewPlayer() {
        cancelWatchdog();
        stopProxy();
        try {
            videoView.stopPlayback();
        } catch (Exception ignored) {
        }
        inWebMode = true;
        webToggleButton.setText("Native");
        errorContainer.setVisibility(View.GONE);
        videoView.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        loadingStatusText.setText("Opening web player...");
        loadingContainer.setVisibility(View.VISIBLE);

        String targetUrl;
        if (isShort) {
            targetUrl = "https://m.youtube.com/shorts/" + encodeId(videoId);
        } else {
            targetUrl = "https://m.youtube.com/watch?v=" + encodeId(videoId);
        }
        webView.loadUrl(targetUrl);
    }

    private void resolveAndStartPlayback() {
        cancelWatchdog();
        stopProxy();
        isPrepared = false;
        inWebMode = false;
        webToggleButton.setText("Web");
        webView.setVisibility(View.GONE);
        webView.loadUrl("about:blank");
        videoView.setVisibility(View.VISIBLE);

        final int currentAttempt = ++attemptCounter;

        errorContainer.setVisibility(View.GONE);
        loadingStatusText.setText("Connecting direct stream...");
        loadingContainer.setVisibility(View.VISIBLE);

        resolveExecutor.execute(new Runnable() {
            @Override
            public void run() {
                // Tier 1: Direct residential IP InnerTube with fresh visitorData
                ResolvedDirect direct = resolveDirectOnDevice(videoId);
                if (direct != null) {
                    final String url = direct.url;
                    final Map<String, String> headers = direct.headers;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || currentAttempt != attemptCounter || inWebMode) {
                                return;
                            }
                            beginVideoViewStream(url, headers, Build.VERSION.SDK_INT < 21);
                        }
                    });
                    return;
                }

                // Tier 2: Render backend proxy
                usingBackendFallback = true;
                resolveViaBackendOnWorker(currentAttempt);
            }
        });
    }

    private void resolveViaBackendOnly() {
        cancelWatchdog();
        stopProxy();
        isPrepared = false;
        final int currentAttempt = ++attemptCounter;

        errorContainer.setVisibility(View.GONE);
        loadingStatusText.setText("Trying backup server...");
        loadingContainer.setVisibility(View.VISIBLE);

        resolveExecutor.execute(new Runnable() {
            @Override
            public void run() {
                resolveViaBackendOnWorker(currentAttempt);
            }
        });
    }

    private void resolveViaBackendOnWorker(final int currentAttempt) {
        updateStatusFromWorker(currentAttempt, "Trying backup server...");
        final String encodedId = encodeId(videoId);
        final String resolveUrl = backendUrl + "/resolve?id=" + encodedId;
        final String streamUrl = backendUrl + "/stream?id=" + encodedId;

        try {
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
            headers.put("Accept", "application/json");

            String body = NetworkUtils.getString(resolveUrl, headers);
            JSONObject obj = new JSONObject(body);
            boolean ok = obj.optBoolean("ok", true);
            if (!ok) {
                // Tier 3: Automatic WebView fallback on real devices!
                fallbackToWebOrError(currentAttempt, obj.optString("detail", "Native stream unavailable"));
                return;
            }
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || currentAttempt != attemptCounter || inWebMode) {
                        return;
                    }
                    beginVideoViewStream(streamUrl, null, Build.VERSION.SDK_INT < 21);
                }
            });
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : "Unable to load stream";
            fallbackToWebOrError(currentAttempt, msg);
        }
    }

    private void fallbackToWebOrError(final int currentAttempt, final String reason) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || currentAttempt != attemptCounter || inWebMode) {
                    return;
                }
                if (Build.VERSION.SDK_INT >= 19) {
                    // On Android 4.4+ / modern phones, WebView plays YouTube smoothly right away!
                    startWebViewPlayer();
                } else {
                    // On Android 4.1.2 (Galaxy Tab 2), show error card with manual Web Player option too.
                    showError(reason);
                }
            }
        });
    }

    private String fetchVisitorData() {
        if (sCachedVisitorData != null && sCachedVisitorData.length() > 10) {
            return sCachedVisitorData;
        }
        try {
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("User-Agent", CHROME_DESKTOP_UA);
            headers.put("Accept-Language", "en-US,en;q=0.9");
            String raw = NetworkUtils.getString("https://www.youtube.com/sw.js_data", headers);
            Matcher m = Pattern.compile("\"([A-Za-z0-9_%-]{16,80})\"").matcher(raw);
            while (m.find()) {
                String candidate = m.group(1);
                if (candidate != null && (candidate.startsWith("Cgt") || candidate.startsWith("Cg"))) {
                    sCachedVisitorData = candidate;
                    return candidate;
                }
            }
        } catch (Exception ignored) {
        }
        return sCachedVisitorData;
    }

    private ResolvedDirect resolveDirectOnDevice(String vid) {
        String visitorData = fetchVisitorData();

        ResolvedDirect vr = tryInnerTubeClient(vid, "ANDROID_VR", "1.65.10", "28", ANDROID_VR_UA, visitorData, false);
        if (vr != null) {
            return vr;
        }
        ResolvedDirect tvEmbed = tryInnerTubeClient(vid, "TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "85", CHROME_DESKTOP_UA, visitorData, true);
        if (tvEmbed != null) {
            return tvEmbed;
        }
        ResolvedDirect webEmbed = tryInnerTubeClient(vid, "WEB_EMBEDDED_PLAYER", "1.20250101.01.00", "56", CHROME_DESKTOP_UA, visitorData, true);
        if (webEmbed != null) {
            return webEmbed;
        }
        return tryInnerTubeClient(vid, "IOS", "20.10.4", "5", IOS_UA, visitorData, false);
    }

    private ResolvedDirect tryInnerTubeClient(
            String vid,
            String clientName,
            String clientVersion,
            String clientIdHeader,
            String userAgent,
            String visitorData,
            boolean includeEmbedContext
    ) {
        try {
            JSONObject clientObj = new JSONObject();
            clientObj.put("clientName", clientName);
            clientObj.put("clientVersion", clientVersion);
            clientObj.put("hl", "en");
            clientObj.put("gl", "US");
            if (visitorData != null && visitorData.length() > 0) {
                clientObj.put("visitorData", visitorData);
            }
            if ("ANDROID_VR".equals(clientName)) {
                clientObj.put("deviceMake", "Oculus");
                clientObj.put("deviceModel", "Quest 3");
                clientObj.put("osName", "Android");
                clientObj.put("osVersion", "12L");
                clientObj.put("androidSdkVersion", 32);
            } else if ("IOS".equals(clientName)) {
                clientObj.put("deviceMake", "Apple");
                clientObj.put("deviceModel", "iPhone16,2");
                clientObj.put("osName", "iPhone");
                clientObj.put("osVersion", "18.3.2.22D82");
            }

            JSONObject context = new JSONObject();
            context.put("client", clientObj);
            if (includeEmbedContext) {
                JSONObject thirdParty = new JSONObject();
                thirdParty.put("embedUrl", "https://www.youtube.com/");
                context.put("thirdParty", thirdParty);
            }

            JSONObject payload = new JSONObject();
            payload.put("videoId", vid);
            payload.put("context", context);
            payload.put("contentCheckOk", true);
            payload.put("racyCheckOk", true);

            Map<String, String> reqHeaders = new HashMap<String, String>();
            reqHeaders.put("User-Agent", userAgent);
            reqHeaders.put("X-YouTube-Client-Name", clientIdHeader);
            reqHeaders.put("X-YouTube-Client-Version", clientVersion);
            reqHeaders.put("Origin", "https://www.youtube.com");
            reqHeaders.put("Referer", "https://www.youtube.com/watch?v=" + vid);
            reqHeaders.put("Accept-Language", "en-US,en;q=0.9");
            if (visitorData != null && visitorData.length() > 0) {
                reqHeaders.put("X-Goog-Visitor-Id", visitorData);
            }

            String responseText = NetworkUtils.postJson(
                    "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                    payload.toString(),
                    reqHeaders,
                    5000,
                    7000
            );

            JSONObject json = new JSONObject(responseText);
            JSONObject playability = json.optJSONObject("playabilityStatus");
            if (playability == null || !"OK".equals(playability.optString("status"))) {
                return null;
            }

            JSONObject streamingData = json.optJSONObject("streamingData");
            if (streamingData == null) {
                return null;
            }

            JSONArray formats = streamingData.optJSONArray("formats");
            String bestUrl = null;
            boolean isHls = false;
            int bestScore = -1;

            if (formats != null) {
                for (int i = 0; i < formats.length(); i++) {
                    JSONObject fmt = formats.optJSONObject(i);
                    if (fmt == null) {
                        continue;
                    }
                    String url = fmt.optString("url", "").trim();
                    if (!url.startsWith("http")) {
                        continue;
                    }
                    String mime = fmt.optString("mimeType", "").toLowerCase();
                    if (!mime.contains("video/mp4")) {
                        continue;
                    }
                    int height = fmt.optInt("height", 360);
                    boolean isAvc = mime.contains("avc1");
                    int score = (isAvc ? 1000 : 0) + (height <= 480 ? 500 : 0) + Math.min(height, 480);
                    if (score > bestScore) {
                        bestScore = score;
                        bestUrl = url;
                    }
                }
            }

            if (bestUrl == null && Build.VERSION.SDK_INT >= 21) {
                String hls = streamingData.optString("hlsManifestUrl", "").trim();
                if (hls.startsWith("http")) {
                    bestUrl = hls;
                    isHls = true;
                }
            }

            if (bestUrl == null) {
                return null;
            }

            Map<String, String> streamHeaders = new HashMap<String, String>();
            streamHeaders.put("User-Agent", userAgent);

            if (probePlayable(bestUrl, streamHeaders, isHls)) {
                return new ResolvedDirect(bestUrl, streamHeaders);
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean probePlayable(String url, Map<String, String> headers, boolean isHls) {
        HttpURLConnection conn = null;
        try {
            Map<String, String> probeHeaders = new HashMap<String, String>();
            if (headers != null) {
                probeHeaders.putAll(headers);
            }
            if (!isHls) {
                probeHeaders.put("Range", "bytes=0-1023");
            }
            conn = NetworkUtils.openConnectionFollowingRedirects(url, "GET", probeHeaders, 5000, 6000);
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                return false;
            }
            String ctype = conn.getHeaderField("Content-Type");
            if (ctype != null && ctype.toLowerCase().contains("text/html")) {
                return false;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void beginVideoViewStream(String streamUrl, Map<String, String> headers, boolean useLocalProxy) {
        stopProxy();
        isPrepared = false;
        currentStreamUrl = streamUrl;
        currentStreamHeaders = headers;

        loadingStatusText.setText(R.string.player_buffering);
        loadingContainer.setVisibility(View.VISIBLE);
        errorContainer.setVisibility(View.GONE);

        final int currentAttempt = attemptCounter;

        if (useLocalProxy && streamUrl.toLowerCase().startsWith("https://")) {
            try {
                localStreamProxy = new LocalStreamProxy(streamUrl, headers, new LocalStreamProxy.ErrorListener() {
                    @Override
                    public void onProxyError(final String message) {
                        if (!isPrepared) {
                            fallbackToWebOrError(currentAttempt, message);
                        }
                    }
                });
                String localProxyUrl = localStreamProxy.start();
                videoView.setVideoURI(Uri.parse(localProxyUrl));
            } catch (IOException e) {
                setVideoUriCompat(streamUrl, headers);
            }
        } else {
            setVideoUriCompat(streamUrl, headers);
        }

        videoView.requestFocus();
        startWatchdog(currentAttempt);
    }

    @TargetApi(21)
    private void setVideoUriCompat(String streamUrl, Map<String, String> headers) {
        Uri uri = Uri.parse(streamUrl);
        if (Build.VERSION.SDK_INT >= 21 && headers != null && !headers.isEmpty()) {
            videoView.setVideoURI(uri, headers);
        } else {
            videoView.setVideoURI(uri);
        }
    }

    private void startWatchdog(final int attempt) {
        cancelWatchdog();
        watchdogRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && attempt == attemptCounter && !isPrepared && !inWebMode) {
                    try {
                        videoView.stopPlayback();
                    } catch (Exception ignored) {
                    }
                    if (!usingBackendFallback && backendUrl != null && backendUrl.startsWith("http")) {
                        usingBackendFallback = true;
                        triedProxyFallback = false;
                        resolveViaBackendOnly();
                    } else {
                        fallbackToWebOrError(attempt, "Video buffering timed out. Tap Web Player or Retry.");
                    }
                }
            }
        };
        mainHandler.postDelayed(watchdogRunnable, PLAYBACK_WATCHDOG_MS);
    }

    private void cancelWatchdog() {
        if (watchdogRunnable != null && mainHandler != null) {
            mainHandler.removeCallbacks(watchdogRunnable);
            watchdogRunnable = null;
        }
    }

    private void updateStatusFromWorker(final int attempt, final String status) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && attempt == attemptCounter && !inWebMode) {
                    loadingStatusText.setText(status);
                }
            }
        });
    }

    private void showError(String detail) {
        cancelWatchdog();
        loadingContainer.setVisibility(View.GONE);
        errorDetailText.setText(detail != null ? detail : "Playback failed.");
        errorContainer.setVisibility(View.VISIBLE);
    }

    private String encodeId(String id) {
        try {
            return URLEncoder.encode(id, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return id;
        }
    }

    private void stopProxy() {
        if (localStreamProxy != null) {
            localStreamProxy.stop();
            localStreamProxy = null;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (videoView != null && videoView.isPlaying()) {
            outState.putInt("saved_position_ms", videoView.getCurrentPosition());
        } else {
            outState.putInt("saved_position_ms", savedPositionMs);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (videoView != null && videoView.isPlaying()) {
            savedPositionMs = videoView.getCurrentPosition();
            videoView.pause();
        }
        if (webView != null && inWebMode) {
            webView.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null && inWebMode) {
            webView.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelWatchdog();
        if (resolveExecutor != null) {
            resolveExecutor.shutdownNow();
        }
        if (videoView != null) {
            videoView.stopPlayback();
        }
        if (webView != null) {
            webView.loadUrl("about:blank");
            webView.destroy();
        }
        stopProxy();
    }

    private static final class ResolvedDirect {
        final String url;
        final Map<String, String> headers;

        ResolvedDirect(String url, Map<String, String> headers) {
            this.url = url;
            this.headers = headers;
        }
    }
}
