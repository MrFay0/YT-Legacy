package com.tabtube.app;

import android.app.Activity;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * Fullscreen landscape VideoView player for H.264 + AAC progressive MP4 streams
 * hardware-decoded by the Samsung Galaxy Tab 2's OMAP4430 SoC.
 */
public final class PlayerActivity extends Activity {

    public static final String EXTRA_VIDEO_ID = "extra_video_id";
    public static final String EXTRA_VIDEO_TITLE = "extra_video_title";
    public static final String EXTRA_BACKEND_URL = "extra_backend_url";

    private VideoView videoView;
    private ProgressBar loadingIndicator;
    private LocalStreamProxy localStreamProxy;
    private int savedPositionMs = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);

        videoView = (VideoView) findViewById(R.id.video_view);
        loadingIndicator = (ProgressBar) findViewById(R.id.player_progress);

        String videoId = getIntent().getStringExtra(EXTRA_VIDEO_ID);
        String backendUrl = getIntent().getStringExtra(EXTRA_BACKEND_URL);

        if (videoId == null || videoId.trim().length() == 0
                || backendUrl == null || backendUrl.trim().length() == 0) {
            Toast.makeText(this, R.string.error_invalid_stream, Toast.LENGTH_LONG).show();
            finish();
            return;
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
                loadingIndicator.setVisibility(View.GONE);
                // API 16 note: VideoView.setOnInfoListener requires API 17, so attach on MediaPlayer directly.
                mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                    @Override
                    public boolean onInfo(MediaPlayer mediaPlayer, int what, int extra) {
                        if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                            loadingIndicator.setVisibility(View.VISIBLE);
                            return true;
                        } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                            loadingIndicator.setVisibility(View.GONE);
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
                loadingIndicator.setVisibility(View.GONE);
            }
        });

        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                loadingIndicator.setVisibility(View.GONE);
                Toast.makeText(
                        PlayerActivity.this,
                        "Playback error (" + what + ", " + extra + "). Check backend URL or video availability.",
                        Toast.LENGTH_LONG
                ).show();
                return true;
            }
        });

        startPlayback(backendUrl.trim(), videoId.trim());
    }

    private void startPlayback(String backendUrl, String videoId) {
        loadingIndicator.setVisibility(View.VISIBLE);
        String encodedId;
        try {
            encodedId = URLEncoder.encode(videoId, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            encodedId = videoId;
        }

        String normalizedBackend = backendUrl.endsWith("/")
                ? backendUrl.substring(0, backendUrl.length() - 1)
                : backendUrl;
        String streamUrl = normalizedBackend + "/stream?id=" + encodedId;

        if (streamUrl.toLowerCase().startsWith("https://")) {
            try {
                localStreamProxy = new LocalStreamProxy(streamUrl);
                String localProxyUrl = localStreamProxy.start();
                videoView.setVideoURI(Uri.parse(localProxyUrl));
            } catch (IOException e) {
                videoView.setVideoURI(Uri.parse(streamUrl));
            }
        } else {
            videoView.setVideoURI(Uri.parse(streamUrl));
        }
        videoView.requestFocus();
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
        if (videoView != null) {
            videoView.stopPlayback();
        }
        if (localStreamProxy != null) {
            localStreamProxy.stop();
            localStreamProxy = null;
        }
    }
}
