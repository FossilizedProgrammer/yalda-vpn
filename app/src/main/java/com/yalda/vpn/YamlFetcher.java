package com.yalda.vpn;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class YamlFetcher {
    private static final String TAG = "YaldaVpn";
    private static final int MAX_BYTES = 6 * 1024 * 1024;

    public interface Callback {
        void onResult(boolean ok, String msg);
    }

    private YamlFetcher() {}

    public static File profileFile(Context context) {
        return new File(context.getFilesDir(), "profile.yaml");
    }

    public static void download(final Context context, final String urlStr, final Callback cb) {
        final java.util.ArrayList<String> urls = new java.util.ArrayList<>();
        urls.add(urlStr);
        download(context, urls, cb);
    }

    public static void download(final Context context, final java.util.List<String> urls, final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String used = fetchAny(urls, profileFile(context));
                    long size = profileFile(context).length();
                    AppLog.d(TAG, "Profile source used: " + used);
                    cb.onResult(true, "Profile updated (" + (size / 1024) + " KB)");
                } catch (Exception e) {
                    AppLog.e(TAG, "Download failed: " + e);
                    cb.onResult(false, e.getClass().getSimpleName() + ": " + messageOf(e));
                }
            }
        }, "yalda-fetch").start();
    }

    /** Tries each URL in order and returns the first one that gives a valid profile. */
    public static String fetchAny(java.util.List<String> urls, File target) throws Exception {
        if (urls == null || urls.isEmpty()) {
            throw new IllegalArgumentException("Empty URL");
        }
        Exception last = null;
        for (String url : urls) {
            if (url == null || url.trim().isEmpty()) {
                continue;
            }
            try {
                AppLog.d(TAG, "Trying profile source: " + url);
                long size = fetchToFile(url.trim(), target);
                if (size > 0) {
                    return url.trim();
                }
            } catch (Exception e) {
                last = e;
                AppLog.w(TAG, "Profile source failed: " + url + " : " + e);
            }
        }
        if (last != null) {
            throw last;
        }
        throw new IllegalArgumentException("Empty URL");
    }

    /** True when a profile source points to a local file instead of an http(s) URL. */
    public static boolean isLocalSource(String source) {
        if (source == null) {
            return false;
        }
        String text = source.trim();
        return !text.startsWith("http://") && !text.startsWith("https://");
    }

    public static long fetchToFile(String urlStr, File target) throws Exception {
        String current = urlStr.trim();
        if (current.isEmpty()) {
            throw new IllegalArgumentException("Empty URL");
        }
        if (isLocalSource(current)) {
            return copyLocalFile(current, target);
        }
        HttpURLConnection conn = null;
        InputStream input = null;
        try {
            for (int hop = 0; hop < 6; hop++) {
                URL url = new URL(current);
                String protocol = url.getProtocol();
                if (!"http".equals(protocol) && !"https".equals(protocol)) {
                    throw new IllegalArgumentException("Unsupported URL");
                }
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "YaldaVPN/1.1");
                conn.setRequestProperty("Accept", "*/*");
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400 && code != 304) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.isEmpty()) {
                        throw new IllegalStateException("Redirect without a location");
                    }
                    current = new URL(url, location).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IllegalStateException("HTTP " + code);
                }
                input = conn.getInputStream();
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                int total = 0;
                while ((n = input.read(chunk)) != -1) {
                    total += n;
                    if (total > MAX_BYTES) {
                        throw new IllegalStateException("Profile is too large");
                    }
                    buffer.write(chunk, 0, n);
                }
                byte[] data = buffer.toByteArray();
                if (data.length < 32) {
                    throw new IllegalStateException("Profile is empty");
                }
                String text = new String(data, StandardCharsets.UTF_8);
                String lower = text.toLowerCase();
                if (lower.contains("<html") || lower.contains("<!doctype html")) {
                    throw new IllegalStateException("Server returned a web page");
                }
                if (!text.contains("proxies") && !text.contains("proxy-providers")) {
                    throw new IllegalStateException("Not a Clash profile");
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                File temp = new File(target.getAbsolutePath() + ".tmp");
                FileOutputStream out = new FileOutputStream(temp);
                try {
                    out.write(data);
                    out.flush();
                } finally {
                    out.close();
                }
                if (target.exists()) {
                    target.delete();
                }
                if (!temp.renameTo(target)) {
                    throw new IllegalStateException("Could not save the profile");
                }
                AppLog.d(TAG, "Downloaded " + data.length + " bytes to " + target);
                return data.length;
            }
            throw new IllegalStateException("Too many redirects");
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

    /** Copies a local YAML/JSON profile file to the target after the same checks as a download. */
    private static long copyLocalFile(String source, File target) throws Exception {
        String path = source.startsWith("file://") ? Uri.parse(source).getPath() : source;
        if (path == null || path.trim().isEmpty()) {
            throw new IllegalArgumentException("Bad file path");
        }
        File file = new File(path);
        if (!file.isFile()) {
            throw new IllegalStateException("File not found");
        }
        if (file.length() > MAX_BYTES) {
            throw new IllegalStateException("Profile is too large");
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        InputStream input = new java.io.FileInputStream(file);
        try {
            byte[] chunk = new byte[8192];
            int n;
            int total = 0;
            while ((n = input.read(chunk)) != -1) {
                total += n;
                if (total > MAX_BYTES) {
                    throw new IllegalStateException("Profile is too large");
                }
                buffer.write(chunk, 0, n);
            }
        } finally {
            input.close();
        }
        byte[] data = buffer.toByteArray();
        String text = new String(data, StandardCharsets.UTF_8);
        String lower = text.toLowerCase();
        if (data.length < 32) {
            throw new IllegalStateException("Profile is empty");
        }
        if (lower.contains("<html") || lower.contains("<!doctype html")) {
            throw new IllegalStateException("The file is a web page");
        }
        if (!text.contains("proxies") && !text.contains("proxy-providers")) {
            throw new IllegalStateException("Not a Clash profile");
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File temp = new File(target.getAbsolutePath() + ".tmp");
        FileOutputStream out = new FileOutputStream(temp);
        try {
            out.write(data);
            out.flush();
        } finally {
            out.close();
        }
        if (target.exists()) {
            target.delete();
        }
        if (!temp.renameTo(target)) {
            throw new IllegalStateException("Could not save the profile");
        }
        AppLog.d(TAG, "Copied local profile " + data.length + " bytes to " + target);
        return data.length;
    }

    private static String messageOf(Exception e) {
        return e.getMessage() == null ? "error" : e.getMessage();
    }
}
