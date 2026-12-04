package com.tabtube.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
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
 * Dark-themed, minimal YouTube search interface tuned for Android 4.1.2 (API 16)
 * and 1 GB RAM tablets. Uses a ListView with ViewHolder pattern, an 8 MB LruCache
 * thumbnail loader, runtime backend URL settings, and 1-click GitHub auto-updates.
 */
public final class MainActivity extends Activity {

    private static final String PREFS_NAME = "tabtube_prefs";
    private static final String KEY_BACKEND_URL = "backend_url";
    public static final String DEFAULT_BACKEND_URL = "https://yt-legacy.onrender.com";

    private EditText searchInput;
    private Button searchButton;
    private Button shortsButton;
    private Button settingsButton;
    private ProgressBar loadingProgress;
    private TextView statusText;
    private ListView resultsListView;

    private SharedPreferences prefs;
    private ThumbnailLoader thumbnailLoader;
    private VideoAdapter videoAdapter;
    private ExecutorService searchExecutor;
    private Handler mainHandler;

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
        shortsButton = (Button) findViewById(R.id.btn_shorts);
        settingsButton = (Button) findViewById(R.id.btn_settings);
        loadingProgress = (ProgressBar) findViewById(R.id.progress_loading);
        statusText = (TextView) findViewById(R.id.tv_status);
        resultsListView = (ListView) findViewById(R.id.lv_results);

        TextView versionText = (TextView) findViewById(R.id.tv_version);
        versionText.setText("v" + BuildConfig.VERSION_NAME);

        resultsListView.setAdapter(videoAdapter);

        searchButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerSearch();
            }
        });

        shortsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerShortsFeed();
            }
        });

        settingsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBackendSettingsDialog();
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
                VideoItem item = videoAdapter.getItem(position);
                if (item == null) {
                    return;
                }
                Intent intent = new Intent(MainActivity.this, PlayerActivity.class);
                intent.putExtra(PlayerActivity.EXTRA_VIDEO_ID, item.id);
                intent.putExtra(PlayerActivity.EXTRA_VIDEO_TITLE, item.title);
                intent.putExtra(PlayerActivity.EXTRA_BACKEND_URL, getBackendUrl());
                startActivity(intent);
            }
        });

        updateInitialStatus();

        // Check GitHub Releases in the background on app startup.
        UpdateManager.checkForUpdates(this);
    }

    private void updateInitialStatus() {
        String url = getBackendUrl();
        if (!isValidBackendUrl(url)) {
            statusText.setVisibility(View.VISIBLE);
            statusText.setText(R.string.status_configure_backend);
        } else {
            statusText.setVisibility(View.VISIBLE);
            statusText.setText(R.string.status_ready_to_search);
        }
    }

    private String getBackendUrl() {
        String raw = prefs.getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL);
        if (raw == null) {
            return "";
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

        final String backendUrl = getBackendUrl();
        if (!isValidBackendUrl(backendUrl)) {
            Toast.makeText(this, R.string.error_set_backend_first, Toast.LENGTH_LONG).show();
            showBackendSettingsDialog();
            return;
        }

        setLoadingState(true, getString(R.string.status_searching));
        fetchVideoList(backendUrl, backendUrl + "/search?q=" + encodeQuery(query));
    }

    private void triggerShortsFeed() {
        hideKeyboard();

        final String backendUrl = getBackendUrl();
        if (!isValidBackendUrl(backendUrl)) {
            Toast.makeText(this, R.string.error_set_backend_first, Toast.LENGTH_LONG).show();
            showBackendSettingsDialog();
            return;
        }

        final String topic = searchInput.getText().toString().trim();
        String endpoint = topic.length() > 0
                ? backendUrl + "/shorts?topic=" + encodeQuery(topic)
                : backendUrl + "/shorts";
        setLoadingState(true, "Loading Shorts...");
        fetchVideoList(backendUrl, endpoint);
    }

    private String encodeQuery(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private void fetchVideoList(final String backendUrl, final String requestUrl) {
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
                            if (isFinishing()) {
                                return;
                            }
                            videoAdapter.setItems(parsed, backendUrl);
                            if (parsed.isEmpty()) {
                                setLoadingState(false, getString(R.string.status_no_results));
                            } else {
                                setLoadingState(false, null);
                                resultsListView.setSelection(0);
                            }
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            setLoadingState(false, "Search failed: " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    private void setLoadingState(boolean loading, String message) {
        loadingProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        searchButton.setEnabled(!loading);
        if (message != null && message.length() > 0) {
            statusText.setVisibility(View.VISIBLE);
            statusText.setText(message);
        } else {
            statusText.setVisibility(View.GONE);
        }
    }

    private void showBackendSettingsDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        input.setHint("https://your-backend.onrender.com");
        String current = prefs.getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL);
        input.setText(current);
        if (current != null) {
            input.setSelection(current.length());
        }

        int padPx = (int) (16 * getResources().getDisplayMetrics().density);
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
                prefs.edit().putString(KEY_BACKEND_URL, entered).apply();
                thumbnailLoader.clearCache();
                updateInitialStatus();
                Toast.makeText(MainActivity.this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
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
