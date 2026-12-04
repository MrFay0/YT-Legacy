package com.tabtube.app;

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

import org.json.JSONObject;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fullscreen VideoView player for H.264 + AAC progressive MP4 streams
 * hardware-decoded by the Samsung Galaxy Tab 2's OMAP4430 SoC (and modern Android phones).
 * Pre-resolves the stream via /resolve, attaches a 25-second playback watchdog so it never
 * hangs indefinitely on a loading spinner, and provides clear Retry / Back error recovery.
 */
public final class PlayerActivity extends Activity {

    public static final String EXTRA_VIDEO_ID = "extra_video_id";
    public static final String EXTRA_VIDEO_TITLE = "extra_video_title";
    public static final String EXTRA_BACKEND_URL = "extra_backend_url";
    public static final String EXTRA_IS_SHORT = "extra_is_short";

    private static final long PLAYBACK_WATCHDOG_MS = 28000L;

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
    private boolean triedProxyFallback = false;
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

        if (videoId == null || videoId.trim().length() == 0
                || backendUrl == null || backendUrl.trim().length() == 0) {
            Toast.makeText(this, R.string.error_invalid_stream, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        videoId = videoId.trim();
        backendUrl = backendUrl.trim();
        while (backendUrl.endsWith("/")) {
            backendUrl = backendUrl.substring(0, backendUrl.length() - 1);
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
                // On API 21+, if direct HTTPS VideoView failed, retry once via LocalStreamProxy.
                if (!triedProxyFallback && Build.VERSION.SDK_INT >= 21) {
                    triedProxyFallback = true;
                    beginVideoViewStream(true);
                    return true;
                }
                showError("MediaPlayer error (" + what + ", " + extra + "). Tap Retry or try another video.");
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
        loadingStatusText.setText(R.string.player_connecting);
        loadingContainer.setVisibility(View.VISIBLE);

        final String encodedId = encodeId(videoId);
        final String resolveUrl = backendUrl + "/resolve?id=" + encodedId;

        resolveExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "application/json");

                    String body = NetworkUtils.getString(resolveUrl, headers);
                    JSONObject obj = new JSONObject(body);
                    boolean ok = obj.optBoolean("ok", true);
                    if (!ok) {
                        final String detail = obj.optString("detail", "Backend could not resolve stream.");
                        postError(currentAttempt, detail);
                        return;
                    }

                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || currentAttempt != attemptCounter) {
                                return;
                            }
                            boolean useLocalProxy = Build.VERSION.SDK_INT < 21;
                            beginVideoViewStream(useLocalProxy);
                        }
                    });
                } catch (final Exception e) {
                    // If an older backend without /resolve returns 404, still attempt /stream directly.
                    String msg = e.getMessage() != null ? e.getMessage() : "Unable to reach server";
                    if (msg.contains("HTTP 404") || msg.contains("HTTP error 404")) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (isFinishing() || currentAttempt != attemptCounter) {
                                    return;
                                }
                                beginVideoViewStream(Build.VERSION.SDK_INT < 21);
                            }
                        });
                    } else {
                        postError(currentAttempt, msg);
                    }
                }
            }
        });
    }

    private void beginVideoViewStream(boolean useLocalProxy) {
        stopProxy();
        isPrepared = false;
        loadingStatusText.setText(R.string.player_buffering);
        loadingContainer.setVisibility(View.VISIBLE);
        errorContainer.setVisibility(View.GONE);

        String streamUrl = backendUrl + "/stream?id=" + encodeId(videoId);
        final int currentAttempt = attemptCounter;

        if (useLocalProxy && streamUrl.toLowerCase().startsWith("https://")) {
            try {
                localStreamProxy = new LocalStreamProxy(streamUrl, new LocalStreamProxy.ErrorListener() {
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
                videoView.setVideoURI(Uri.parse(streamUrl));
            }
        } else {
            videoView.setVideoURI(Uri.parse(streamUrl));
        }

        videoView.requestFocus();
        startWatchdog(currentAttempt);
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
                    showError("Video buffering timed out. The server may be waking up or YouTube throttled this video — tap Retry.");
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
}
