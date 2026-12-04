package com.tabtube.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * 1-Click GitHub Releases Auto-Updater for Android 4.1.2 (API 16).
 * Checks the latest GitHub Release tag (format v1.0.<number>), compares against
 * BuildConfig.VERSION_CODE, downloads the signed APK via NetworkUtils (TLS 1.2 +
 * manual redirects), and immediately launches Android's package installer.
 */
public final class UpdateManager {

    public static final String GITHUB_OWNER = "YOUR_GITHUB_USERNAME";
    public static final String GITHUB_REPO = "YOUR_REPO_NAME";

    private static final String APK_FILE_NAME = "TabTubeUpdate.apk";
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private UpdateManager() {
    }

    public static void checkForUpdates(final Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        if ("YOUR_GITHUB_USERNAME".equals(GITHUB_OWNER) || "YOUR_REPO_NAME".equals(GITHUB_REPO)) {
            return;
        }

        Thread checkThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String apiUrl = "https://api.github.com/repos/"
                            + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/latest";

                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "application/vnd.github.v3+json");

                    String jsonResponse = NetworkUtils.getString(apiUrl, headers);
                    JSONObject releaseJson = new JSONObject(jsonResponse);

                    final String tagName = releaseJson.optString("tag_name", "").trim();
                    int remoteVersionCode = parseBuildNumberFromTag(tagName);
                    if (remoteVersionCode <= BuildConfig.VERSION_CODE) {
                        return;
                    }

                    final String apkDownloadUrl = findApkDownloadUrl(releaseJson.optJSONArray("assets"));
                    if (apkDownloadUrl == null || apkDownloadUrl.length() == 0) {
                        return;
                    }

                    MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!activity.isFinishing()) {
                                showUpdateDialog(activity, tagName, apkDownloadUrl);
                            }
                        }
                    });
                } catch (Exception ignored) {
                    // Fail silently on startup if offline or rate-limited.
                }
            }
        });
        checkThread.setName("TabTube-UpdateCheck");
        checkThread.start();
    }

    private static int parseBuildNumberFromTag(String tagName) {
        if (tagName == null || tagName.length() == 0) {
            return -1;
        }
        String normalized = tagName.startsWith("v") || tagName.startsWith("V")
                ? tagName.substring(1)
                : tagName;
        String[] parts = normalized.split("\\.");
        if (parts.length == 0) {
            return -1;
        }
        try {
            return Integer.parseInt(parts[parts.length - 1].trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String findApkDownloadUrl(JSONArray assets) {
        if (assets == null) {
            return null;
        }
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            String downloadUrl = asset.optString("browser_download_url", "");
            if (name.toLowerCase().endsWith(".apk") && downloadUrl.length() > 0) {
                return downloadUrl;
            }
        }
        return null;
    }

    private static void showUpdateDialog(
            final Activity activity,
            final String tagName,
            final String apkDownloadUrl
    ) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle("Update Available (" + tagName + ")");
        builder.setMessage(
                "A newer version of TabTube is ready to install.\n"
                        + "Current: v" + BuildConfig.VERSION_NAME
                        + "  ->  Latest: " + tagName
        );
        builder.setCancelable(true);
        builder.setPositiveButton("Update Now", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                startApkDownload(activity, tagName, apkDownloadUrl);
            }
        });
        builder.show();
    }

    private static void startApkDownload(
            final Activity activity,
            final String tagName,
            final String apkDownloadUrl
    ) {
        final ProgressDialog progressDialog = new ProgressDialog(activity);
        progressDialog.setTitle("Downloading " + tagName);
        progressDialog.setMessage("Downloading update APK...");
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progressDialog.setIndeterminate(false);
        progressDialog.setMax(100);
        progressDialog.setProgress(0);
        progressDialog.setCancelable(false);
        progressDialog.show();

        Thread downloadThread = new Thread(new Runnable() {
            @Override
            public void run() {
                File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                final File apkFile = new File(downloadsDir, APK_FILE_NAME);
                try {
                    if (apkFile.exists()) {
                        apkFile.delete();
                    }

                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
                    headers.put("Accept", "application/octet-stream");

                    NetworkUtils.downloadFile(
                            apkDownloadUrl,
                            apkFile,
                            headers,
                            new NetworkUtils.DownloadProgressListener() {
                                private int lastPercent = -1;

                                @Override
                                public void onProgress(final long bytesDownloaded, final long totalBytes) {
                                    if (totalBytes > 0) {
                                        final int percent = (int) Math.min(100L, (bytesDownloaded * 100L) / totalBytes);
                                        if (percent != lastPercent) {
                                            lastPercent = percent;
                                            MAIN_HANDLER.post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (!activity.isFinishing() && progressDialog.isShowing()) {
                                                        progressDialog.setIndeterminate(false);
                                                        progressDialog.setProgress(percent);
                                                    }
                                                }
                                            });
                                        }
                                    } else if (lastPercent != -2) {
                                        lastPercent = -2;
                                        MAIN_HANDLER.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                if (!activity.isFinishing() && progressDialog.isShowing()) {
                                                    progressDialog.setIndeterminate(true);
                                                }
                                            }
                                        });
                                    }
                                }
                            }
                    );

                    MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            if (progressDialog.isShowing()) {
                                progressDialog.dismiss();
                            }
                            if (!activity.isFinishing()) {
                                installApk(activity, apkFile);
                            }
                        }
                    });
                } catch (final Exception e) {
                    MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            if (progressDialog.isShowing()) {
                                progressDialog.dismiss();
                            }
                            if (!activity.isFinishing()) {
                                Toast.makeText(
                                        activity,
                                        "Update download failed: " + e.getMessage(),
                                        Toast.LENGTH_LONG
                                ).show();
                            }
                        }
                    });
                }
            }
        });
        downloadThread.setName("TabTube-UpdateDownload");
        downloadThread.start();
    }

    private static void installApk(Activity activity, File apkFile) {
        Intent installIntent = new Intent(Intent.ACTION_VIEW);
        installIntent.setDataAndType(
                Uri.fromFile(apkFile),
                "application/vnd.android.package-archive"
        );
        installIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(installIntent);
    }
}
