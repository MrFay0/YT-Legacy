package com.tabtube.app;

import android.annotation.TargetApi;
import android.app.Activity;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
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

/**
 * Fullscreen VideoView player for H.264 + AAC progressive MP4 streams
 * hardware-decoded by the Samsung Galaxy Tab 2's OMAP4430 SoC and modern Android phones.
 *
 * Resolution Strategy:
 *   Tier 1 (Instant, ~0.5s): Direct YouTube InnerTube API from the device's own residential IP
 *          (avoids cloud datacenter bot blocks and backend proxy latency).
 *   Tier 2 (Backup): User's Render proxy backend (/resolve -> /stream) with parallel relay racing.
 */
public final class PlayerActivity extends Activity {

    public static final String EXTRA_VIDEO_ID = "extra_video_id";
    public static final String EXTRA_VIDEO_TITLE = "extra_video_title";
    public static final String EXTRA_BACKEND_URL = "extra_backend_url";
    public static final String EXTRA_IS_SHORT = "extra_is_short";

    private static final long PLAYBACK_WATCHDOG_MS = 22000L;

    private static final String ANDROID_VR_UA =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
    private static final String IOS_UA =
            "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)";
    private static final String TV_UA =
            "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version";

    private VideoView videoView;
    private View loadingContainer;
    private TextView loadingStatusText;
    private View errorContainer;
    private TextView errorDetailText;
    private TextView titleText;

    private LocalStreamProxy localStreamProxy;
    private ExecutorService resolveExecutor;
    private Handler mainHandler;
    private Runnable watchdogRunnable;

    private String videoId;
    private String backendUrl;
    private boolean isShort;
    private int savedPositionMs = 0;
    private boolean isPrepared = false;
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
        loadingContainer = findViewById(R.id.player_loading_container);
        loadingStatusText = (TextView) findViewById(R.id.tv_player_loading_status);
        errorContainer = findViewById(R.id.player_error_container);
        errorDetailText = (TextView) findViewById(R.id.tv_player_error_detail);
        titleText = (TextView) findViewById(R.id.tv_player_title);

        Button backTop = (Button) findViewById(R.id.btn_player_back);
        Button retryTop = (Button) findViewById(R.id.btn_player_retry_top);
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
                usingBackendFallback = false;
                triedProxyFallback = false;
                resolveAndStartPlayback();
            }
        };

        backTop.setOnClickListener(backClick);
        errorBack.setOnClickListener(backClick);
        retryTop.setOnClickListener(retryClick);
        errorRetry.setOnClickListener(retryClick);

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
                // 1. If direct HTTPS playback on API 21+ failed, try local proxy bridge once.
                if (!triedProxyFallback && Build.VERSION.SDK_INT >= 21 && currentStreamUrl != null) {
                    triedProxyFallback = true;
                    beginVideoViewStream(currentStreamUrl, currentStreamHeaders, true);
                    return true;
                }
                // 2. If direct residential InnerTube failed, fall back to Render backend stream.
                if (!usingBackendFallback && backendUrl != null && backendUrl.startsWith("http")) {
                    usingBackendFallback = true;
                    triedProxyFallback = false;
                    resolveViaBackendOnly();
                    return true;
                }
                showError("Playback error (" + what + ", " + extra + "). Tap Retry or try another video.");
                return true;
            }
        });

        resolveAndStartPlayback();
    }

    private void resolveAndStartPlayback() {
        cancelWatchdog();
        stopProxy();
        isPrepared = false;
        final int currentAttempt = ++attemptCounter;

        errorContainer.setVisibility(View.GONE);
        loadingStatusText.setText("Connecting direct stream...");
        loadingContainer.setVisibility(View.VISIBLE);

        resolveExecutor.execute(new Runnable() {
            @Override
            public void run() {
                // Tier 1: Fast direct InnerTube from the device's residential/mobile IP (~0.5s)
                ResolvedDirect direct = resolveDirectOnDevice(videoId);
                if (direct != null) {
                    final String url = direct.url;
                    final Map<String, String> headers = direct.headers;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || currentAttempt != attemptCounter) {
                                return;
                            }
                            beginVideoViewStream(url, headers, Build.VERSION.SDK_INT < 21);
                        }
                    });
                    return;
                }

                // Tier 2: Fall back to Render backend proxy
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
                postError(currentAttempt, obj.optString("detail", "Server could not extract this video."));
                return;
            }
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || currentAttempt != attemptCounter) {
                        return;
                    }
                    beginVideoViewStream(streamUrl, null, Build.VERSION.SDK_INT < 21);
                }
            });
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : "Unable to load stream";
            if (msg.contains("HTTP 404") || msg.contains("HTTP error 404")) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || currentAttempt != attemptCounter) {
                            return;
                        }
                        beginVideoViewStream(streamUrl, null, Build.VERSION.SDK_INT < 21);
                    }
                });
            } else {
                postError(currentAttempt, msg);
            }
        }
    }

    /**
     * Queries YouTube InnerTube directly from the tablet/phone's own IP (bypassing cloud datacenter bot checks).
     * Verifies the candidate URL with a tiny byte-range probe before returning it.
     */
    private ResolvedDirect resolveDirectOnDevice(String vid) {
        ResolvedDirect vr = tryInnerTubeClient(vid, "ANDROID_VR", "1.60.19", "28", ANDROID_VR_UA, true);
        if (vr != null) {
            return vr;
        }
        ResolvedDirect ios = tryInnerTubeClient(vid, "IOS", "19.45.4", "5", IOS_UA, false);
        if (ios != null) {
            return ios;
        }
        return tryInnerTubeClient(vid, "TVHTML5", "7.20250101.10.00", "7", TV_UA, false);
    }

    private ResolvedDirect tryInnerTubeClient(
            String vid,
            String clientName,
            String clientVersion,
            String clientIdHeader,
            String userAgent,
            boolean isAndroidVr
    ) {
        try {
            JSONObject clientObj = new JSONObject();
            clientObj.put("clientName", clientName);
            clientObj.put("clientVersion", clientVersion);
            clientObj.put("hl", "en");
            clientObj.put("gl", "US");
            if (isAndroidVr) {
                clientObj.put("deviceMake", "Oculus");
                clientObj.put("deviceModel", "Quest 3");
                clientObj.put("osName", "Android");
                clientObj.put("osVersion", "12L");
                clientObj.put("androidSdkVersion", 32);
            } else if ("IOS".equals(clientName)) {
                clientObj.put("deviceMake", "Apple");
                clientObj.put("deviceModel", "iPhone16,2");
                clientObj.put("osName", "iPhone");
                clientObj.put("osVersion", "18.1.0.22B83");
            }

            JSONObject context = new JSONObject();
            context.put("client", clientObj);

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

            String responseText = NetworkUtils.postJson(
                    "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                    payload.toString(),
                    reqHeaders,
                    6000,
                    8000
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
                    // Prefer H.264 <= 480p (itag 18 = 360p) for smooth Galaxy Tab 2 & fast startup.
                    int score = (isAvc ? 1000 : 0) + (height <= 480 ? 500 : 0) + Math.min(height, 480);
                    if (score > bestScore) {
                        bestScore = score;
                        bestUrl = url;
                    }
                }
            }

            // On API 21+ (modern phones), HLS manifest is also a great backup if no progressive MP4.
            if (bestUrl == null && Build.VERSION.SDK_INT >= 21) {
                String hls = streamingData.optString("hlsManifestUrl", "").trim();
                if (hls.startsWith("http")) {
                    bestUrl = hls;
                }
            }

            if (bestUrl == null) {
                return null;
            }

            Map<String, String> streamHeaders = new HashMap<String, String>();
            streamHeaders.put("User-Agent", userAgent);

            if (probePlayable(bestUrl, streamHeaders)) {
                return new ResolvedDirect(bestUrl, streamHeaders);
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean probePlayable(String url, Map<String, String> headers) {
        HttpURLConnection conn = null;
        try {
            Map<String, String> probeHeaders = new HashMap<String, String>();
            if (headers != null) {
                probeHeaders.putAll(headers);
            }
            probeHeaders.put("Range", "bytes=0-1023");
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
                            postError(currentAttempt, message);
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
                if (!isFinishing() && attempt == attemptCounter && !isPrepared) {
                    try {
                        videoView.stopPlayback();
                    } catch (Exception ignored) {
                    }
                    if (!usingBackendFallback && backendUrl != null && backendUrl.startsWith("http")) {
                        usingBackendFallback = true;
                        triedProxyFallback = false;
                        resolveViaBackendOnly();
                    } else {
                        showError("Video buffering timed out. Tap Retry or try another video.");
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
                if (!isFinishing() && attempt == attemptCounter) {
                    loadingStatusText.setText(status);
                }
            }
        });
    }

    private void postError(final int attempt, final String detail) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && attempt == attemptCounter) {
                    showError(detail);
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
