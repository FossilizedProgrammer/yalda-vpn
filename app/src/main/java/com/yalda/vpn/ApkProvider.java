package com.yalda.vpn;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;

/**
 * Hands the downloaded update APK to the Android installer. Only that one file
 * in the cache is readable, which is what a file:// URI would expose to any app.
 */
public final class ApkProvider extends ContentProvider {
    public static final String AUTHORITY = "com.yalda.vpn.updates";

    @Override
    public boolean onCreate() {
        return true;
    }

    private File fileFor(Uri uri) {
        if (getContext() == null) {
            return null;
        }
        String name = uri.getLastPathSegment();
        File file = new File(getContext().getCacheDir(), "YaldaVPN-update.apk");
        return file.getName().equals(name) ? file : null;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
        File file = fileFor(uri);
        if (file == null || !"r".equals(mode)) {
            throw new java.io.FileNotFoundException(String.valueOf(uri));
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                        String sortOrder) {
        File file = fileFor(uri);
        if (file == null || !file.exists()) {
            return null;
        }
        String[] columns = projection != null ? projection
                : new String[]{"_display_name", "_size", "_data"};
        android.database.MatrixCursor cursor = new android.database.MatrixCursor(columns);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            String col = columns[i];
            if ("_display_name".equals(col) || "display_name".equals(col)) {
                row[i] = file.getName();
            } else if ("_size".equals(col) || "size".equals(col)) {
                row[i] = file.length();
            } else if ("_data".equals(col)) {
                row[i] = file.getAbsolutePath();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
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
