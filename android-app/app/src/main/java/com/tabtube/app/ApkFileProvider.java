package com.tabtube.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Zero-dependency ContentProvider (API 16+ safe) that serves the downloaded update APK
 * via a content:// URI so Android 7-15 Package Installer opens directly without needing
 * AndroidX FileProvider or external storage permissions.
 */
public final class ApkFileProvider extends ContentProvider {

    public static final String APK_MIME_TYPE = "application/vnd.android.package-archive";
    public static final String ALLOWED_APK_NAME = "TabTubeUpdate.apk";

    public static File getUpdatesDir(Context context) {
        File dir = new File(context.getCacheDir(), "updates");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File getApkFile(Context context) {
        return new File(getUpdatesDir(context), ALLOWED_APK_NAME);
    }

    public static Uri getUriForApk(Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".apkprovider/" + ALLOWED_APK_NAME);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return APK_MIME_TYPE;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file = resolveAllowedFile(uri);
        if (file == null || !file.exists()) {
            return null;
        }
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE };
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] values = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                values[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                values[i] = Long.valueOf(file.length());
            } else {
                values[i] = null;
            }
        }
        cursor.addRow(values);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolveAllowedFile(uri);
        if (file == null || !file.exists()) {
            throw new FileNotFoundException("Update APK not found: " + uri);
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private File resolveAllowedFile(Uri uri) {
        Context context = getContext();
        if (context == null || uri == null) {
            return null;
        }
        String segment = uri.getLastPathSegment();
        if (!ALLOWED_APK_NAME.equals(segment)) {
            return null;
        }
        return getApkFile(context);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
