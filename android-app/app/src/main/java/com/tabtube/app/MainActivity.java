package com.tabtube.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridView;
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
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Authentic YouTube Dark interface tuned for Android 4.1.2 (API 16) through Android 15.
 * Features full-height tall screen support, dynamic personalized Home feed (/feed),
 * edge-to-edge 16:9 video cards, 2-column vertical 9:16 Shorts grid, pure WebView playback,
 * and 1-click APK auto-update via ApkFileProvider.
 */
public final class MainActivity extends Activity {

    private static final String PREFS_NAME = "tabtube_prefs";
    private static final String KEY_BACKEND_URL = "backend_url";
    private static final String KEY_INTERESTS = "recent_interests";
    public static final String DEFAULT_BACKEND_URL = "https://yt-legacy.onrender.com";

    private static final String[] VIDEO_CATEGORY_LABELS = {
            "All", "Music", "Gaming", "Tech", "Nature 4K", "Science"
    };
    private static final String[] VIDEO_CATEGORY_QUERIES = {
            "__HOME_FEED__",
            "official music videos",
            "gaming highlights",
            "android tech review",
            "4k nature documentary",
            "space science explained"
    };
    private static final String[] FALLBACK_HOME_QUERIES = {
            "trending videos today",
            "viral videos new",
            "top music videos official",
            "gaming highlights funny",
            "latest tech reviews",
            "science space documentary",
            "comedy skits popular",
            "sports highlights best"
    };
    private static final String[] SHORTS_TOPICS = {
            "For You", "Funny", "Tech", "Music", "Gaming", "Animals"
    };

    private EditText searchInput;
    private Button searchButton;
    private View clearSearchButton;
    private View searchToggleButton;
    private View settingsButton;
    private Button retryButton;
    private LinearLayout searchBarContainer;
    private LinearLayout chipsContainer;
    private LinearLayout statusRow;
    private ProgressBar loadingProgress;
    private TextView statusText;
    private ListView resultsListView;
    private GridView shortsGridView;
    private Button loadMoreButton;

    private View tabVideos;
    private View tabShorts;
    private TextView tabVideosIcon;
    private TextView tabShortsIcon;
    private TextView tabVideosText;
    private TextView tabShortsText;

    private SharedPreferences prefs;
    private ThumbnailLoader thumbnailLoader;
    private VideoAdapter videoAdapter;
    private VideoAdapter shortsAdapter;
    private ExecutorService searchExecutor;
    private Handler mainHandler;
    private final Random random = new Random();

    private boolean isShortsTab = false;
    private boolean searchBarExpanded = true;
    private String activeVideoCategory = "All";
    private String activeShortsTopic = "For You";
    private String activeQuery = "__HOME_FEED__";
    private int currentFeedSeed = 1;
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
        videoAdapter = new VideoAdapter(this, thumbnailLoader, false);
        shortsAdapter = new VideoAdapter(this, thumbnailLoader, true);
        currentFeedSeed = nextRandomSeed();

        searchInput = (EditText) findViewById(R.id.et_search);
        searchButton = (Button) findViewById(R.id.btn_search);
        clearSearchButton = findViewById(R.id.btn_clear_search);
        searchToggleButton = findViewById(R.id.btn_search_toggle);
        settingsButton = findViewById(R.id.btn_settings);
        retryButton = (Button) findViewById(R.id.btn_retry);
        searchBarContainer = (LinearLayout) findViewById(R.id.ll_search_bar);
        chipsContainer = (LinearLayout) findViewById(R.id.ll_chips);
        statusRow = (LinearLayout) findViewById(R.id.ll_status_row);
        loadingProgress = (ProgressBar) findViewById(R.id.progress_loading);
        statusText = (TextView) findViewById(R.id.tv_status);
        resultsListView = (ListView) findViewById(R.id.lv_results);
        shortsGridView = (GridView) findViewById(R.id.gv_shorts);

        tabVideos = findViewById(R.id.tab_videos);
        tabShorts = findViewById(R.id.tab_shorts);
        tabVideosIcon = (TextView) findViewById(R.id.tv_tab_videos_icon);
        tabShortsIcon = (TextView) findViewById(R.id.tv_tab_shorts_icon);
        tabVideosText = (TextView) findViewById(R.id.tv_tab_videos);
        tabShortsText = (TextView) findViewById(R.id.tv_tab_shorts);

        TextView versionText = (TextView) findViewById(R.id.tv_version);
        versionText.setText("v" + BuildConfig.VERSION_NAME);

        setupLoadMoreFooter();
        resultsListView.setAdapter(videoAdapter);
        shortsGridView.setAdapter(shortsAdapter);

        searchButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerSearch();
            }
        });

        clearSearchButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchInput.setText("");
                searchInput.requestFocus();
            }
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                clearSearchButton.setVisibility(s != null && s.length() > 0 ? View.VISIBLE : View.GONE);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        searchToggleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchBarExpanded = !searchBarExpanded;
                searchBarContainer.setVisibility(searchBarExpanded ? View.VISIBLE : View.GONE);
                if (searchBarExpanded) {
                    searchInput.requestFocus();
                    showKeyboard();
                } else {
                    hideKeyboard();
                }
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
                currentFeedSeed = nextRandomSeed();
                reloadCurrentFeed();
            }
        });

        tabVideos.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isShortsTab) {
                    currentFeedSeed = nextRandomSeed();
                    switchTab(false);
                } else {
                    // Tapping Home while already on Home refreshes with a brand-new feed like YouTube
                    activeVideoCategory = "All";
                    activeQuery = "__HOME_FEED__";
                    searchInput.setText("");
                    currentFeedSeed = nextRandomSeed();
                    rebuildChips();
                    reloadCurrentFeed();
                }
            }
        });

        tabShorts.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                currentFeedSeed = nextRandomSeed();
                if (!isShortsTab) {
                    switchTab(true);
                } else {
                    reloadCurrentFeed();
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
                openVideoPlayer(videoAdapter.getItem(position), false);
            }
        });

        shortsGridView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= shortsAdapter.getCount()) {
                    return;
                }
                openVideoPlayer(shortsAdapter.getItem(position), true);
            }
        });

        AbsListView.OnScrollListener infiniteScrollListener = new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                VideoAdapter activeAdapter = isShortsTab ? shortsAdapter : videoAdapter;
                if (!isLoadingFeed && !isLoadingMore && activeAdapter.getCount() >= 8) {
                    if (firstVisibleItem + visibleItemCount >= totalItemCount - 2) {
                        loadNextPage();
                    }
                }
            }
        };
        resultsListView.setOnScrollListener(infiniteScrollListener);
        shortsGridView.setOnScrollListener(infiniteScrollListener);

        updateBottomNavUi();
        rebuildChips();

        // Auto-load a fresh randomized YouTube Home feed immediately on startup
        reloadCurrentFeed();

        // Check GitHub Releases in the background on app startup
        UpdateManager.checkForUpdates(this);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        UpdateManager.onRequestPermissionsResult(this, requestCode, permissions, grantResults);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        UpdateManager.onActivityResult(this, requestCode, resultCode);
    }

    private int nextRandomSeed() {
        return Math.abs(random.nextInt(999999)) + 1;
    }

    private void recordUserInterest(String rawTerm) {
        if (rawTerm == null) {
            return;
        }
        String term = rawTerm.replace(",", " ").trim();
        if (term.length() < 2
                || "YouTube".equalsIgnoreCase(term)
                || "YouTube Shorts".equalsIgnoreCase(term)
                || "__HOME_FEED__".equals(term)) {
            return;
        }
        if (term.length() > 36) {
            term = term.substring(0, 36).trim();
        }
        String existing = prefs.getString(KEY_INTERESTS, "");
        List<String> list = new ArrayList<String>();
        list.add(term);
        if (existing != null && existing.length() > 0) {
            String[] parts = existing.split(",");
            for (int i = 0; i < parts.length && list.size() < 6; i++) {
                String p = parts[i].trim();
                if (p.length() >= 2 && !p.equalsIgnoreCase(term)) {
                    list.add(p);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(",");
            }
            sb.append(list.get(i));
        }
        prefs.edit().putString(KEY_INTERESTS, sb.toString()).apply();
    }

    private String getSavedInterests() {
        String raw = prefs.getString(KEY_INTERESTS, "");
        return raw != null ? raw.trim() : "";
    }

    private void openVideoPlayer(VideoItem item, boolean isShort) {
        if (item == null) {
            return;
        }
        if (!isShort) {
            recordUserInterest(item.channel);
        }
        Intent intent = new Intent(MainActivity.this, PlayerActivity.class);
        intent.putExtra(PlayerActivity.EXTRA_VIDEO_ID, item.id);
        intent.putExtra(PlayerActivity.EXTRA_VIDEO_TITLE, item.title);
        intent.putExtra(PlayerActivity.EXTRA_BACKEND_URL, getBackendUrl());
        intent.putExtra(PlayerActivity.EXTRA_IS_SHORT, isShort);
        startActivity(intent);
    }

    private void setupLoadMoreFooter() {
        int pad = dpToPx(12);
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(pad, pad, pad, pad);

        loadMoreButton = new Button(this);
        loadMoreButton.setText(R.string.action_load_more);
        loadMoreButton.setTextColor(Color.parseColor("#F1F1F1"));
        loadMoreButton.setTextSize(13f);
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
        searchBarExpanded = !shorts;
        searchBarContainer.setVisibility(searchBarExpanded ? View.VISIBLE : View.GONE);
        resultsListView.setVisibility(shorts ? View.GONE : View.VISIBLE);
        shortsGridView.setVisibility(shorts ? View.VISIBLE : View.GONE);
        updateBottomNavUi();
        rebuildChips();
        reloadCurrentFeed();
    }

    private void updateBottomNavUi() {
        int activeWhite = Color.parseColor("#FFFFFF");
        int activeRed = Color.parseColor("#FF0000");
        int inactiveGray = Color.parseColor("#909090");
        if (isShortsTab) {
            tabVideosIcon.setTextColor(inactiveGray);
            tabVideosText.setTextColor(inactiveGray);
            tabVideosText.setTypeface(null, Typeface.NORMAL);
            tabShortsIcon.setTextColor(activeRed);
            tabShortsText.setTextColor(activeWhite);
            tabShortsText.setTypeface(null, Typeface.BOLD);
        } else {
            tabVideosIcon.setTextColor(activeWhite);
            tabVideosText.setTextColor(activeWhite);
            tabVideosText.setTypeface(null, Typeface.BOLD);
            tabShortsIcon.setTextColor(inactiveGray);
            tabShortsText.setTextColor(inactiveGray);
            tabShortsText.setTypeface(null, Typeface.NORMAL);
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
            chip.setPadding(dpToPx(13), dpToPx(7), dpToPx(13), dpToPx(7));
            chip.setBackgroundResource(selected ? R.drawable.bg_chip_selected : R.drawable.bg_chip_unselected);
            chip.setTextColor(selected ? Color.parseColor("#0F0F0F") : Color.parseColor("#F1F1F1"));
            chip.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);

            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            params.rightMargin = dpToPx(8);
            chip.setLayoutParams(params);

            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    currentFeedSeed = nextRandomSeed();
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
        recordUserInterest(query);
        isShortsTab = false;
        resultsListView.setVisibility(View.VISIBLE);
        shortsGridView.setVisibility(View.GONE);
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
        fetchFeedPage(backendUrl, 0, false, isShortsTab, currentFeedSeed);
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
        if (!isShortsTab) {
            loadMoreButton.setEnabled(false);
            loadMoreButton.setText("Loading more...");
        }
        fetchFeedPage(backendUrl, currentPage + 1, true, isShortsTab, currentFeedSeed);
    }

    private String buildEndpointUrl(String backendUrl, int page, boolean shorts, int seed) {
        if (shorts) {
            return backendUrl + "/shorts?topic=" + encodeQuery(activeShortsTopic)
                    + "&page=" + page + "&seed=" + seed;
        }
        if ("__HOME_FEED__".equals(activeQuery)) {
            String interests = getSavedInterests();
            String url = backendUrl + "/feed?page=" + page + "&seed=" + seed;
            if (interests.length() > 0) {
                url = url + "&interests=" + encodeQuery(interests);
            }
            return url;
        }
        return backendUrl + "/search?q=" + encodeQuery(activeQuery) + "&page=" + page;
    }

    private String buildFallbackHomeSearchUrl(String backendUrl, int page, int seed) {
        int idx = Math.abs(seed + page) % FALLBACK_HOME_QUERIES.length;
        return backendUrl + "/search?q=" + encodeQuery(FALLBACK_HOME_QUERIES[idx]) + "&page=" + page;
    }

    private String encodeQuery(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private void fetchFeedPage(
            final String backendUrl,
            final int page,
            final boolean append,
            final boolean forShorts,
            final int seed
    ) {
        final int requestId = ++activeRequestId;
        final String requestUrl = buildEndpointUrl(backendUrl, page, forShorts, seed);
        final boolean isHomeFeedRequest = !forShorts && "__HOME_FEED__".equals(activeQuery);

        searchExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "application/json");

                    String body;
                    try {
                        body = NetworkUtils.getString(requestUrl, headers);
                    } catch (Exception primaryError) {
                        // Graceful fallback if older backend does not yet have /feed deployed
                        if (isHomeFeedRequest && primaryError.getMessage() != null
                                && primaryError.getMessage().contains("404")) {
                            body = NetworkUtils.getString(
                                    buildFallbackHomeSearchUrl(backendUrl, page, seed),
                                    headers
                            );
                        } else {
                            throw primaryError;
                        }
                    }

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

                            VideoAdapter targetAdapter = forShorts ? shortsAdapter : videoAdapter;
                            if (append) {
                                targetAdapter.appendItems(parsed, backendUrl);
                                if (!forShorts) {
                                    loadMoreButton.setEnabled(true);
                                    loadMoreButton.setText(R.string.action_load_more);
                                    loadMoreButton.setVisibility(View.VISIBLE);
                                }
                            } else {
                                targetAdapter.setItems(parsed, backendUrl);
                                if (parsed.isEmpty()) {
                                    setStatusState(false, getString(R.string.status_no_results), true);
                                    loadMoreButton.setVisibility(View.GONE);
                                } else {
                                    setStatusState(false, null, false);
                                    if (forShorts) {
                                        shortsGridView.setSelection(0);
                                    } else {
                                        resultsListView.setSelection(0);
                                        loadMoreButton.setEnabled(true);
                                        loadMoreButton.setText(R.string.action_load_more);
                                        loadMoreButton.setVisibility(View.VISIBLE);
                                    }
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
                                if (!forShorts) {
                                    loadMoreButton.setEnabled(true);
                                    loadMoreButton.setText(R.string.action_load_more);
                                }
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
                currentFeedSeed = nextRandomSeed();
                reloadCurrentFeed();
            }
        });
        builder.setNegativeButton(R.string.action_cancel, null);
        builder.show();
    }

    private void showKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && searchInput != null) {
            imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
        }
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
