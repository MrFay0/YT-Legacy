package com.tabtube.app;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 1-Click GitHub Releases Auto-Updater for Android 4.1.2 (API 16) through Android 15.
 * - Uses ApkFileProvider (content://) on Android 7+ so no storage permission is needed
 *   and the official Android Package Installer opens directly (never Termux/file pickers).
 * - Automatically requests WRITE_EXTERNAL_STORAGE on Android 6.0 (API 23) if needed.
 * - Automatically prompts for "Install unknown apps" permission on Android 8+ (API 26+)
 *   and resumes APK installation as soon as the user returns.
 */
public final class UpdateManager {

    public static final String GITHUB_OWNER = "MrFay0";
    public static final String GITHUB_REPO = "YT-Legacy";

    public static final int REQUEST_CODE_STORAGE_PERMISSION = 4101;
    public static final int REQUEST_CODE_UNKNOWN_SOURCES = 4102;

    private static final String APK_FILE_NAME = ApkFileProvider.ALLOWED_APK_NAME;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static String pendingTagName;
    private static String pendingApkDownloadUrl;
    private static File pendingInstallApkFile;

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

    public static void onRequestPermissionsResult(
            Activity activity,
            int requestCode,
            String[] permissions,
            int[] grantResults
    ) {
        if (requestCode != REQUEST_CODE_STORAGE_PERMISSION) {
            return;
        }
        String tag = pendingTagName;
        String url = pendingApkDownloadUrl;
        pendingTagName = null;
        pendingApkDownloadUrl = null;
        if (tag != null && url != null && activity != null && !activity.isFinishing()) {
            // Proceed even if denied by falling back to app-specific external/cache dir
            startApkDownload(activity, tag, url);
        }
    }

    public static void onActivityResult(Activity activity, int requestCode, int resultCode) {
        if (requestCode != REQUEST_CODE_UNKNOWN_SOURCES) {
            return;
        }
        File fileToInstall = pendingInstallApkFile;
        pendingInstallApkFile = null;
        if (fileToInstall != null && fileToInstall.exists() && activity != null && !activity.isFinishing()) {
            launchInstallerNow(activity, fileToInstall);
        }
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
                prepareAndDownload(activity, tagName, apkDownloadUrl);
            }
        });
        builder.setNegativeButton(R.string.action_cancel, null);
        builder.show();
    }

    private static void prepareAndDownload(Activity activity, String tagName, String apkDownloadUrl) {
        // On Android 6.0 (API 23 only), request WRITE_EXTERNAL_STORAGE automatically before downloading.
        // On Android 7+ (API 24+), we save to app-private cache served via ApkFileProvider (no storage permission needed).
        if (Build.VERSION.SDK_INT == 23 && !hasWriteStoragePermission(activity)) {
            pendingTagName = tagName;
            pendingApkDownloadUrl = apkDownloadUrl;
            requestWriteStoragePermission(activity);
            return;
        }
        startApkDownload(activity, tagName, apkDownloadUrl);
    }

    @TargetApi(23)
    private static boolean hasWriteStoragePermission(Activity activity) {
        return activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    @TargetApi(23)
    private static void requestWriteStoragePermission(Activity activity) {
        activity.requestPermissions(
                new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE },
                REQUEST_CODE_STORAGE_PERMISSION
        );
    }

    private static File resolveDownloadTargetFile(Activity activity) {
        if (Build.VERSION.SDK_INT >= 24) {
            return ApkFileProvider.getApkFile(activity);
        }
        // API 16-23: prefer public Downloads if writable, otherwise app-specific external Downloads
        File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs()) && downloadsDir.canWrite()) {
            return new File(downloadsDir, APK_FILE_NAME);
        }
        File extFiles = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (extFiles != null && (extFiles.exists() || extFiles.mkdirs())) {
            return new File(extFiles, APK_FILE_NAME);
        }
        return ApkFileProvider.getApkFile(activity);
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
                final File apkFile = resolveDownloadTargetFile(activity);
                try {
                    File parent = apkFile.getParentFile();
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs();
                    }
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

                    apkFile.setReadable(true, false);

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

    private static void installApk(final Activity activity, final File apkFile) {
        if (Build.VERSION.SDK_INT >= 26 && !canRequestPackageInstallsCompat(activity)) {
            pendingInstallApkFile = apkFile;
            AlertDialog.Builder builder = new AlertDialog.Builder(activity);
            builder.setTitle("Allow App Updates");
            builder.setMessage("Please enable \"Allow from this source\" so TabTube can open the Android Package Installer.");
            builder.setPositiveButton("Open Settings", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    openUnknownSourcesSettingsCompat(activity);
                }
            });
            builder.setNegativeButton(R.string.action_cancel, null);
            builder.show();
            return;
        }
        launchInstallerNow(activity, apkFile);
    }

    @TargetApi(26)
    private static boolean canRequestPackageInstallsCompat(Activity activity) {
        try {
            return activity.getPackageManager().canRequestPackageInstalls();
        } catch (Exception e) {
            return true;
        }
    }

    @TargetApi(26)
    private static void openUnknownSourcesSettingsCompat(Activity activity) {
        try {
            Intent intent = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())
            );
            activity.startActivityForResult(intent, REQUEST_CODE_UNKNOWN_SOURCES);
        } catch (Exception e) {
            Toast.makeText(activity, "Enable Install Unknown Apps for TabTube in Settings.", Toast.LENGTH_LONG).show();
        }
    }

    private static void launchInstallerNow(Activity activity, File apkFile) {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                Uri contentUri = ApkFileProvider.getUriForApk(activity);

                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(contentUri, ApkFileProvider.APK_MIME_TYPE);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);

                // Explicitly prefer Android's system Package Installer so third-party apps (e.g. Termux) are never picked.
                String installerPkg = findSystemPackageInstaller(activity, intent);
                if (installerPkg != null) {
                    intent.setPackage(installerPkg);
                    activity.grantUriPermission(installerPkg, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } else {
                    grantUriToAllResolvers(activity, intent, contentUri);
                }

                activity.startActivity(intent);
            } else {
                Intent installIntent = new Intent(Intent.ACTION_VIEW);
                installIntent.setDataAndType(Uri.fromFile(apkFile), ApkFileProvider.APK_MIME_TYPE);
                installIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(installIntent);
            }
        } catch (Exception firstError) {
            // Fallback to ACTION_INSTALL_PACKAGE
            try {
                Uri fallbackUri = Build.VERSION.SDK_INT >= 24
                        ? ApkFileProvider.getUriForApk(activity)
                        : Uri.fromFile(apkFile);
                Intent fallback = new Intent(Intent.ACTION_INSTALL_PACKAGE);
                fallback.setData(fallbackUri);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivity(fallback);
            } catch (Exception secondError) {
                Toast.makeText(
                        activity,
                        "Could not open Package Installer: " + secondError.getMessage(),
                        Toast.LENGTH_LONG
                ).show();
            }
        }
    }

    private static String findSystemPackageInstaller(Activity activity, Intent intent) {
        try {
            PackageManager pm = activity.getPackageManager();
            List<ResolveInfo> resolvers = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolvers == null) {
                return null;
            }
            for (int i = 0; i < resolvers.size(); i++) {
                ResolveInfo info = resolvers.get(i);
                if (info != null && info.activityInfo != null && info.activityInfo.packageName != null) {
                    String pkg = info.activityInfo.packageName;
                    String lower = pkg.toLowerCase();
                    if (lower.contains("packageinstaller") || lower.contains("appinstaller")) {
                        return pkg;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static void grantUriToAllResolvers(Activity activity, Intent intent, Uri uri) {
        try {
            PackageManager pm = activity.getPackageManager();
            List<ResolveInfo> resolvers = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolvers != null) {
                for (int i = 0; i < resolvers.size(); i++) {
                    ResolveInfo info = resolvers.get(i);
                    if (info != null && info.activityInfo != null && info.activityInfo.packageName != null) {
                        activity.grantUriPermission(
                                info.activityInfo.packageName,
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                        );
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }
}
