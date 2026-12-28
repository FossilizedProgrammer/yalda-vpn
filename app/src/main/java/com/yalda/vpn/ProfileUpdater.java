package com.yalda.vpn;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks the profile sources every 30 minutes. When the file on the server changed,
 * the next connect downloads it before connecting.
 */
public final class ProfileUpdater {
    private static final String TAG = "YaldaVpn";
    private static final long CHECK_INTERVAL_MS = 30L * 60L * 1000L;
    private static final int MAX_BYTES = 6 * 1024 * 1024;

    private ProfileUpdater() {}

    public static void schedule(Context context) {
        try {
            AlarmManager alarm = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarm == null) {
                return;
            }
            Intent intent = new Intent(context, ProfileCheckReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pending = PendingIntent.getBroadcast(context, 42, intent, flags);
            alarm.setInexactRepeating(AlarmManager.ELAPSED_REALTIME,
                    android.os.SystemClock.elapsedRealtime() + CHECK_INTERVAL_MS,
                    CHECK_INTERVAL_MS, pending);
        } catch (Exception e) {
            AppLog.w(TAG, "profile check schedule failed: " + e);
        }
    }

    /** Returns true when a source file changed on the server. */
    public static boolean checkForChange(Context context) {
        SharedPreferences prefs = Settings.prefs(context);
        String savedSha = prefs.getString("profile_sha", "");
        File profile = YamlFetcher.profileFile(context);
        if (savedSha == null || savedSha.isEmpty() || !profile.exists()) {
            return false;
        }
        ArrayList<String> urls = Settings.enabledProfileUrls(context);
        for (String rawUrl : urls) {
            String url = rawUrl == null ? "" : rawUrl.trim();
            if (url.isEmpty()) {
                continue;
            }
            try {
                Result result = fetch(url, prefs);
                if (result == null) {
                    continue;
                }
                if (result.notModified) {
                    AppLog.d(TAG, "profile check: unchanged (304) " + url);
                    return false;
                }
                String head = sha256(result.data);
                boolean changed = !head.equals(savedSha);
                AppLog.d(TAG, "profile check: " + (changed ? "changed" : "unchanged") + " " + url);
                if (changed) {
                    prefs.edit().putBoolean("update_pending", true).apply();
                }
                return changed;
            } catch (Exception e) {
                AppLog.w(TAG, "profile check failed " + url + ": " + e);
            }
        }
        return false;
    }

    private static final class Result {
        final boolean notModified;
        final byte[] data;

        Result(boolean notModified, byte[] data) {
            this.notModified = notModified;
            this.data = data;
        }
    }

    private static Result fetch(String urlStr, SharedPreferences prefs) throws Exception {
        String current = urlStr;
        HttpURLConnection conn = null;
        InputStream input = null;
        try {
            for (int hop = 0; hop < 6; hop++) {
                URL url = new URL(current);
                String protocol = url.getProtocol();
                if (!"http".equals(protocol) && !"https".equals(protocol)) {
                    return null;
                }
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(20000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "YaldaVPN/1.1");
                conn.setRequestProperty("Accept", "*/*");
                String etag = prefs.getString("etag:" + current, null);
                String modified = prefs.getString("lm:" + current, null);
                if (etag != null && !etag.isEmpty()) {
                    conn.setRequestProperty("If-None-Match", etag);
                }
                if (modified != null && !modified.isEmpty()) {
                    conn.setRequestProperty("If-Modified-Since", modified);
                }
                int code = conn.getResponseCode();
                if (code == 304) {
                    return new Result(true, null);
                }
                if (code >= 300 && code < 400) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.isEmpty()) {
                        return null;
                    }
                    current = new URL(url, location).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    return null;
                }
                String newEtag = conn.getHeaderField("ETag");
                String newModified = conn.getHeaderField("Last-Modified");
                input = conn.getInputStream();
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                int total = 0;
                while ((n = input.read(chunk)) != -1) {
                    total += n;
                    if (total > MAX_BYTES) {
                        return null;
                    }
                    buffer.write(chunk, 0, n);
                }
                byte[] data = buffer.toByteArray();
                if (data.length < 32) {
                    return null;
                }
                SharedPreferences.Editor editor = prefs.edit();
                if (newEtag != null) {
                    editor.putString("etag:" + current, newEtag);
                }
                if (newModified != null) {
                    editor.putString("lm:" + current, newModified);
                }
                editor.apply();
                return new Result(false, data);
            }
            return null;
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** SHA-256 of a file's bytes, or an empty string. */
    public static String hashFile(File file) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    digest.update(buf, 0, n);
                }
                return hex(digest.digest());
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return "";
        }
    }

    private static String sha256(byte[] data) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return hex(digest.digest(data));
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 0xF, 16));
            out.append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

}
