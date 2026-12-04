package com.tabtube.app;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * Pure WebView YouTube Player (API 16+ safe).
 * - Opens naturally in portrait like the official YouTube app (no forced auto-landscape).
 * - Supports YouTube's native HTML5 fullscreen toggle (switches to landscape ONLY when
 *   the user taps the fullscreen button, and restores natural portrait when exiting).
 * - Intercepts YouTube "Open App" intent:// / vnd.youtube: schemes so browsing stays inside TabTube.
 */
public final class PlayerActivity extends Activity {

    public static final String EXTRA_VIDEO_ID = "extra_video_id";
    public static final String EXTRA_VIDEO_TITLE = "extra_video_title";
    public static final String EXTRA_BACKEND_URL = "extra_backend_url";
    public static final String EXTRA_IS_SHORT = "extra_is_short";

    private static final String CHROME_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";

    private View mainContainer;
    private FrameLayout fullscreenContainer;
    private WebView webView;
    private ProgressBar progressBar;
    private TextView titleText;
    private View errorContainer;
    private TextView errorDetailText;

    private View customFullscreenView;
    private WebChromeClient.CustomViewCallback customViewCallback;

    private String videoId;
    private boolean isShort;
    private String initialUrl;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);

        mainContainer = findViewById(R.id.player_main_container);
        fullscreenContainer = (FrameLayout) findViewById(R.id.player_fullscreen_container);
        webView = (WebView) findViewById(R.id.player_webview);
        progressBar = (ProgressBar) findViewById(R.id.player_progress_bar);
        titleText = (TextView) findViewById(R.id.tv_player_title);
        errorContainer = findViewById(R.id.player_error_container);
        errorDetailText = (TextView) findViewById(R.id.tv_player_error_detail);

        View backButton = findViewById(R.id.btn_player_back);
        View reloadButton = findViewById(R.id.btn_player_reload);
        Button errorRetry = (Button) findViewById(R.id.btn_player_error_retry);
        Button errorBack = (Button) findViewById(R.id.btn_player_error_back);

        videoId = getIntent().getStringExtra(EXTRA_VIDEO_ID);
        String videoTitle = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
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

        if (isShort) {
            initialUrl = "https://m.youtube.com/shorts/" + encodeId(videoId);
        } else {
            initialUrl = "https://m.youtube.com/watch?v=" + encodeId(videoId);
        }

        backButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (customFullscreenView != null) {
                    exitFullscreen();
                } else {
                    finish();
                }
            }
        });

        reloadButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                errorContainer.setVisibility(View.GONE);
                webView.setVisibility(View.VISIBLE);
                String current = webView.getUrl();
                if (current != null && current.startsWith("http")) {
                    webView.reload();
                } else {
                    webView.loadUrl(initialUrl);
                }
            }
        });

        errorRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                errorContainer.setVisibility(View.GONE);
                webView.setVisibility(View.VISIBLE);
                webView.loadUrl(initialUrl);
            }
        });

        errorBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        configureWebView();
        webView.loadUrl(initialUrl);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        webView.setBackgroundColor(Color.BLACK);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setUserAgentString(CHROME_MOBILE_UA);
        applyModernWebViewSettings(settings);

        try {
            CookieManager cookieManager = CookieManager.getInstance();
            cookieManager.setAcceptCookie(true);
            acceptThirdPartyCookiesCompat(webView);
            // Request native YouTube Dark Theme so the player matches TabTube seamlessly
            String existing = cookieManager.getCookie("https://m.youtube.com");
            if (existing == null || !existing.contains("PREF=")) {
                cookieManager.setCookie("https://m.youtube.com", "PREF=f6=40000&hl=en; domain=.youtube.com; path=/");
            }
        } catch (Exception ignored) {
        }

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress >= 100) {
                    progressBar.setVisibility(View.GONE);
                } else {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                }
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && title.trim().length() > 0) {
                    String clean = title.replace(" - YouTube", "").trim();
                    if (clean.length() > 0 && !"YouTube".equalsIgnoreCase(clean)) {
                        titleText.setText(clean);
                    }
                }
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customFullscreenView != null) {
                    if (callback != null) {
                        callback.onCustomViewHidden();
                    }
                    return;
                }
                customFullscreenView = view;
                customViewCallback = callback;

                fullscreenContainer.removeAllViews();
                fullscreenContainer.addView(
                        view,
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                        )
                );
                fullscreenContainer.setVisibility(View.VISIBLE);
                mainContainer.setVisibility(View.GONE);

                setSystemUiFullscreen(true);
                if (!isShort) {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                }
            }

            @Override
            public void onHideCustomView() {
                exitFullscreen();
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url == null) {
                    return false;
                }
                String lower = url.toLowerCase();
                // Keep all YouTube browsing inside TabTube instead of launching external apps / showing errors
                if (lower.startsWith("intent://") || lower.startsWith("vnd.youtube:")
                        || lower.startsWith("youtube://") || lower.startsWith("market://")) {
                    String fallback = extractFallbackUrl(url);
                    if (fallback != null && fallback.startsWith("http")) {
                        view.loadUrl(fallback);
                    }
                    return true;
                }
                if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    return false;
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progressBar.setVisibility(View.GONE);
                // Gently hide "Open App" promotional banners on mobile YouTube for a native app feel
                injectCleanYouTubeCss(view);
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (failingUrl != null && failingUrl.equals(view.getUrl())) {
                    progressBar.setVisibility(View.GONE);
                    errorDetailText.setText(description != null ? description : "Unable to load YouTube page.");
                    errorContainer.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void injectCleanYouTubeCss(WebView view) {
        try {
            String js = "javascript:(function(){"
                    + "var s=document.getElementById('tabtube-clean-style');"
                    + "if(!s){s=document.createElement('style');s.id='tabtube-clean-style';"
                    + "s.innerHTML='ytm-promoted-sparkles-web-renderer,ytm-app-banner-renderer,.open-in-app-button{display:none!important;}';"
                    + "document.head.appendChild(s);}"
                    + "})();";
            view.loadUrl(js);
        } catch (Exception ignored) {
        }
    }

    private String extractFallbackUrl(String intentUrl) {
        int idx = intentUrl.indexOf("S.browser_fallback_url=");
        if (idx < 0) {
            return null;
        }
        int start = idx + "S.browser_fallback_url=".length();
        int end = intentUrl.indexOf(';', start);
        String encoded = end > start ? intentUrl.substring(start, end) : intentUrl.substring(start);
        try {
            return java.net.URLDecoder.decode(encoded, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private void exitFullscreen() {
        if (customFullscreenView == null) {
            return;
        }
        fullscreenContainer.removeView(customFullscreenView);
        fullscreenContainer.setVisibility(View.GONE);
        mainContainer.setVisibility(View.VISIBLE);
        customFullscreenView = null;

        if (customViewCallback != null) {
            try {
                customViewCallback.onCustomViewHidden();
            } catch (Exception ignored) {
            }
            customViewCallback = null;
        }

        setSystemUiFullscreen(false);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }

    @TargetApi(19)
    private void setSystemUiFullscreen(boolean fullscreen) {
        if (fullscreen) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (Build.VERSION.SDK_INT >= 19) {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                );
            }
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (Build.VERSION.SDK_INT >= 19) {
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        }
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

    private String encodeId(String id) {
        try {
            return URLEncoder.encode(id, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return id;
        }
    }

    @Override
    public void onBackPressed() {
        if (customFullscreenView != null) {
            exitFullscreen();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) {
            webView.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (customFullscreenView != null) {
            exitFullscreen();
        }
        if (webView != null) {
            webView.loadUrl("about:blank");
            webView.destroy();
        }
    }
}
