package com.tabtube.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Crimson Cinema dark YouTube & Shorts interface tuned for Android 4.1.2 (API 16)
 * and 1 GB RAM tablets. Matches the modern Preview layout with auto-loaded Trending feed,
 * scrollable category/topic chips, full-width 16:9 cards, infinite scrolling, and bottom tabs.
 */
public final class MainActivity extends Activity {

    private static final String PREFS_NAME = "tabtube_prefs";
    private static final String KEY_BACKEND_URL = "backend_url";
    public static final String DEFAULT_BACKEND_URL = "https://yt-legacy.onrender.com";

    private static final String[] VIDEO_CATEGORY_LABELS = {
            "Trending", "Music", "Tech", "Gaming", "Nature 4K", "Science"
    };
    private static final String[] VIDEO_CATEGORY_QUERIES = {
            "trending videos 2026",
            "official music videos",
            "android tech review",
            "gaming highlights",
            "4k nature documentary",
            "space science explained"
    };
    private static final String[] SHORTS_TOPICS = {
            "For You", "Funny", "Tech", "Music", "Gaming", "Animals"
    };

    private EditText searchInput;
    private Button searchButton;
    private Button settingsButton;
    private Button retryButton;
    private LinearLayout searchBarContainer;
    private LinearLayout chipsContainer;
    private LinearLayout statusRow;
    private ProgressBar loadingProgress;
    private TextView statusText;
    private ListView resultsListView;
    private Button loadMoreButton;

    private View tabVideos;
    private View tabShorts;
    private TextView tabVideosText;
    private TextView tabShortsText;

    private SharedPreferences prefs;
    private ThumbnailLoader thumbnailLoader;
    private VideoAdapter videoAdapter;
    private ExecutorService searchExecutor;
    private Handler mainHandler;

    private boolean isShortsTab = false;
    private String activeVideoCategory = "Trending";
    private String activeShortsTopic = "For You";
    private String activeQuery = "trending videos 2026";
    private int currentPage = 0;
    private boolean isLoadingFeed = false;
    private boolean isLoadingMore = false;
    private int activeRequestId = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        mainHandler = new Handler(Looper.getMainLooper());
        searchExecutor = Executors.newSingleThreadExecutor();
        thumbnailLoader = new ThumbnailLoader();
        videoAdapter = new VideoAdapter(this, thumbnailLoader);

        searchInput = (EditText) findViewById(R.id.et_search);
        searchButton = (Button) findViewById(R.id.btn_search);
        settingsButton = (Button) findViewById(R.id.btn_settings);
        retryButton = (Button) findViewById(R.id.btn_retry);
        searchBarContainer = (LinearLayout) findViewById(R.id.ll_search_bar);
        chipsContainer = (LinearLayout) findViewById(R.id.ll_chips);
        statusRow = (LinearLayout) findViewById(R.id.ll_status_row);
        loadingProgress = (ProgressBar) findViewById(R.id.progress_loading);
        statusText = (TextView) findViewById(R.id.tv_status);
        resultsListView = (ListView) findViewById(R.id.lv_results);

        tabVideos = findViewById(R.id.tab_videos);
        tabShorts = findViewById(R.id.tab_shorts);
        tabVideosText = (TextView) findViewById(R.id.tv_tab_videos);
        tabShortsText = (TextView) findViewById(R.id.tv_tab_shorts);

        TextView versionText = (TextView) findViewById(R.id.tv_version);
        versionText.setText(getString(R.string.subtitle_live) + " \u00B7 v" + BuildConfig.VERSION_NAME);

        setupLoadMoreFooter();
        resultsListView.setAdapter(videoAdapter);

        searchButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerSearch();
            }
        });

        settingsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBackendSettingsDialog();
            }
        });

        retryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reloadCurrentFeed();
            }
        });

        tabVideos.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isShortsTab) {
                    switchTab(false);
                }
            }
        });

        tabShorts.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!isShortsTab) {
                    switchTab(true);
                }
            }
        });

        searchInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || (event != null
                        && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    triggerSearch();
                    return true;
                }
                return false;
            }
        });

        resultsListView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= videoAdapter.getCount()) {
                    return;
                }
                VideoItem item = videoAdapter.getItem(position);
                if (item == null) {
                    return;
                }
                Intent intent = new Intent(MainActivity.this, PlayerActivity.class);
                intent.putExtra(PlayerActivity.EXTRA_VIDEO_ID, item.id);
                intent.putExtra(PlayerActivity.EXTRA_VIDEO_TITLE, item.title);
                intent.putExtra(PlayerActivity.EXTRA_BACKEND_URL, getBackendUrl());
                intent.putExtra(PlayerActivity.EXTRA_IS_SHORT, isShortsTab);
                startActivity(intent);
            }
        });

        resultsListView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                if (!isLoadingFeed && !isLoadingMore && videoAdapter.getCount() >= 8) {
                    if (firstVisibleItem + visibleItemCount >= totalItemCount - 2) {
                        loadNextPage();
                    }
                }
            }
        });

        updateBottomNavUi();
        rebuildChips();

        // Auto-load Trending feed immediately on startup just like Preview.
        reloadCurrentFeed();

        // Check GitHub Releases in the background on app startup.
        UpdateManager.checkForUpdates(this);
    }

    private void setupLoadMoreFooter() {
        int pad = dpToPx(12);
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(pad, pad, pad, pad);

        loadMoreButton = new Button(this);
        loadMoreButton.setText(R.string.action_load_more);
        loadMoreButton.setTextColor(Color.parseColor("#F5F5F7"));
        loadMoreButton.setTextSize(14f);
        loadMoreButton.setBackgroundResource(R.drawable.bg_button_secondary);
        loadMoreButton.setPadding(dpToPx(20), dpToPx(10), dpToPx(20), dpToPx(10));
        loadMoreButton.setVisibility(View.GONE);
        loadMoreButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadNextPage();
            }
        });

        footer.addView(loadMoreButton);
        resultsListView.addFooterView(footer, null, false);
    }

    private void switchTab(boolean shorts) {
        isShortsTab = shorts;
        searchBarContainer.setVisibility(shorts ? View.GONE : View.VISIBLE);
        updateBottomNavUi();
        rebuildChips();
        reloadCurrentFeed();
    }

    private void updateBottomNavUi() {
        int activeColor = Color.parseColor("#E53935");
        int inactiveColor = Color.parseColor("#9E9EAE");
        if (isShortsTab) {
            tabVideos.setBackgroundColor(Color.TRANSPARENT);
            tabVideosText.setTextColor(inactiveColor);
            tabShorts.setBackgroundResource(R.drawable.bg_nav_pill_active);
            tabShortsText.setTextColor(activeColor);
        } else {
            tabVideos.setBackgroundResource(R.drawable.bg_nav_pill_active);
            tabVideosText.setTextColor(activeColor);
            tabShorts.setBackgroundColor(Color.TRANSPARENT);
            tabShortsText.setTextColor(inactiveColor);
        }
    }

    private void rebuildChips() {
        chipsContainer.removeAllViews();
        final String[] labels = isShortsTab ? SHORTS_TOPICS : VIDEO_CATEGORY_LABELS;
        final String active = isShortsTab ? activeShortsTopic : activeVideoCategory;

        for (int i = 0; i < labels.length; i++) {
            final String label = labels[i];
            final int index = i;
            boolean selected = label.equals(active);

            TextView chip = new TextView(this);
            chip.setText(label);
            chip.setTextSize(13f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dpToPx(14), dpToPx(8), dpToPx(14), dpToPx(8));
            chip.setBackgroundResource(selected ? R.drawable.bg_chip_selected : R.drawable.bg_chip_unselected);
            chip.setTextColor(selected ? Color.WHITE : Color.parseColor("#C6C6D4"));

            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            params.rightMargin = dpToPx(8);
            chip.setLayoutParams(params);

            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (isShortsTab) {
                        activeShortsTopic = label;
                        rebuildChips();
                        reloadCurrentFeed();
                    } else {
                        activeVideoCategory = label;
                        activeQuery = VIDEO_CATEGORY_QUERIES[index];
                        searchInput.setText("");
                        rebuildChips();
                        reloadCurrentFeed();
                    }
                }
            });

            chipsContainer.addView(chip);
        }
    }

    private String getBackendUrl() {
        String raw = prefs.getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL);
        if (raw == null || raw.trim().length() == 0 || "YOUR_BACKEND_URL".equals(raw.trim())) {
            return DEFAULT_BACKEND_URL;
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private boolean isValidBackendUrl(String url) {
        if (url == null || url.length() == 0) {
            return false;
        }
        if ("YOUR_BACKEND_URL".equals(url)) {
            return false;
        }
        String lower = url.toLowerCase();
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private void triggerSearch() {
        hideKeyboard();
        final String query = searchInput.getText().toString().trim();
        if (query.length() == 0) {
            Toast.makeText(this, R.string.error_empty_query, Toast.LENGTH_SHORT).show();
            return;
        }
        isShortsTab = false;
        activeVideoCategory = "";
        activeQuery = query;
        updateBottomNavUi();
        rebuildChips();
        reloadCurrentFeed();
    }

    private void reloadCurrentFeed() {
        final String backendUrl = getBackendUrl();
        if (!isValidBackendUrl(backendUrl)) {
            setStatusState(false, getString(R.string.status_configure_backend), false);
            showBackendSettingsDialog();
            return;
        }
        currentPage = 0;
        isLoadingFeed = true;
        isLoadingMore = false;
        loadMoreButton.setVisibility(View.GONE);
        String msg = isShortsTab
                ? getString(R.string.status_loading_shorts)
                : getString(R.string.status_searching);
        setStatusState(true, msg, false);
        fetchFeedPage(backendUrl, 0, false);
    }

    private void loadNextPage() {
        if (isLoadingFeed || isLoadingMore) {
            return;
        }
        final String backendUrl = getBackendUrl();
        if (!isValidBackendUrl(backendUrl)) {
            return;
        }
        isLoadingMore = true;
        loadMoreButton.setEnabled(false);
        loadMoreButton.setText("Loading more...");
        fetchFeedPage(backendUrl, currentPage + 1, true);
    }

    private String buildEndpointUrl(String backendUrl, int page) {
        if (isShortsTab) {
            return backendUrl + "/shorts?topic=" + encodeQuery(activeShortsTopic) + "&page=" + page;
        }
        return backendUrl + "/search?q=" + encodeQuery(activeQuery) + "&page=" + page;
    }

    private String encodeQuery(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private void fetchFeedPage(final String backendUrl, final int page, final boolean append) {
        final int requestId = ++activeRequestId;
        final String requestUrl = buildEndpointUrl(backendUrl, page);

        searchExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "application/json");

                    String body = NetworkUtils.getString(requestUrl, headers);
                    JSONArray jsonArray = new JSONArray(body);

                    final List<VideoItem> parsed = new ArrayList<VideoItem>(jsonArray.length());
                    for (int i = 0; i < jsonArray.length(); i++) {
                        JSONObject obj = jsonArray.optJSONObject(i);
                        if (obj == null) {
                            continue;
                        }
                        String id = obj.optString("id", "").trim();
                        if (id.length() == 0) {
                            continue;
                        }
                        String title = obj.optString("title", "Untitled");
                        String channel = obj.optString("channel", "YouTube");
                        String duration = obj.optString("duration", "");
                        String thumbnail = obj.optString("thumbnail", "");
                        parsed.add(new VideoItem(id, title, channel, duration, thumbnail));
                    }

                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || requestId != activeRequestId) {
                                return;
                            }
                            isLoadingFeed = false;
                            isLoadingMore = false;
                            currentPage = page;

                            if (append) {
                                videoAdapter.appendItems(parsed, backendUrl);
                                loadMoreButton.setEnabled(true);
                                loadMoreButton.setText(R.string.action_load_more);
                                loadMoreButton.setVisibility(View.VISIBLE);
                            } else {
                                videoAdapter.setItems(parsed, backendUrl);
                                if (parsed.isEmpty()) {
                                    setStatusState(false, getString(R.string.status_no_results), true);
                                    loadMoreButton.setVisibility(View.GONE);
                                } else {
                                    setStatusState(false, null, false);
                                    resultsListView.setSelection(0);
                                    loadMoreButton.setEnabled(true);
                                    loadMoreButton.setText(R.string.action_load_more);
                                    loadMoreButton.setVisibility(View.VISIBLE);
                                }
                            }
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || requestId != activeRequestId) {
                                return;
                            }
                            isLoadingFeed = false;
                            isLoadingMore = false;
                            if (append) {
                                loadMoreButton.setEnabled(true);
                                loadMoreButton.setText(R.string.action_load_more);
                                Toast.makeText(MainActivity.this, "Could not load more: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                            } else {
                                setStatusState(false, "Load failed: " + e.getMessage(), true);
                            }
                        }
                    });
                }
            }
        });
    }

    private void setStatusState(boolean loading, String message, boolean showRetry) {
        searchButton.setEnabled(!loading);
        loadingProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        retryButton.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        if (message != null && message.length() > 0) {
            statusRow.setVisibility(View.VISIBLE);
            statusText.setText(message);
        } else {
            statusRow.setVisibility(View.GONE);
        }
    }

    private void showBackendSettingsDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        input.setHint(DEFAULT_BACKEND_URL);
        String current = getBackendUrl();
        input.setText(current);
        input.setSelection(current.length());

        int padPx = dpToPx(16);
        input.setPadding(padPx, padPx, padPx, padPx);

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(R.string.settings_title);
        builder.setMessage(R.string.settings_message);
        builder.setView(input);
        builder.setPositiveButton(R.string.action_save, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String entered = input.getText().toString().trim();
                while (entered.endsWith("/")) {
                    entered = entered.substring(0, entered.length() - 1);
                }
                if (entered.length() == 0) {
                    entered = DEFAULT_BACKEND_URL;
                }
                prefs.edit().putString(KEY_BACKEND_URL, entered).apply();
                thumbnailLoader.clearCache();
                Toast.makeText(MainActivity.this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
                reloadCurrentFeed();
            }
        });
        builder.setNegativeButton(R.string.action_cancel, null);
        builder.show();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && searchInput != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (searchExecutor != null) {
            searchExecutor.shutdownNow();
        }
        if (thumbnailLoader != null) {
            thumbnailLoader.shutdown();
        }
    }
}
