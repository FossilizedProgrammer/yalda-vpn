package com.yalda.vpn;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Reads the latest GitHub release for this app and offers the APK that fits the
 * phone. A private repository answers nothing without a token, so a failed check
 * is silent: the app simply shows no update.
 */
public final class Updater {
    private static final String TAG = "YaldaVpn";
    public static final String REPO = "FossilizedProgrammer/yalda-vpn";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final Pattern VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");
    private static final Pattern APK = Pattern.compile(
            "YaldaVPN-(\\d+\\.\\d+\\.\\d+)-(armeabi-v7a|arm64-v8a|universal)\\.apk");
    private static final long MAX_BYTES = 120L * 1024L * 1024L;

    private static volatile Release latest;
    private static volatile boolean checking;
    private static volatile long lastCheckAt;

    private Updater() {}

    /** A release newer than the running app, with the APK chosen for this phone. */
    public static final class Release {
        public final String version;
        public final String file;
        public final String url;
        public final long size;

        Release(String version, String file, String url, long size) {
            this.version = version;
            this.file = file;
            this.url = url;
            this.size = size;
        }
    }

    public interface Listener {
        /** Called on the main thread with the newer release, or null when there is none. */
        void onResult(Release release);
    }

    public interface Progress {
        /** Called on the main thread with download progress (0..100), or -1 when unknown. */
        void onProgress(int percent);
        void onDone(boolean ok, File file);
    }

    /** The release found by the last check in this process, or null. */
    public static Release known() {
        return latest;
    }

    /** Checks for an update, retrying after a failed check instead of giving up for the whole process. */
    public static void checkOnce(final Context context, final Listener listener) {
        final Release found = latest;
        if (found != null) {
            listener.onResult(found);
            return;
        }
        long now = System.currentTimeMillis();
        if (checking) {
            listener.onResult(latest);
            return;
        }
        if (lastCheckAt > 0L && now - lastCheckAt < 60000L) {
            listener.onResult(latest);
            return;
        }
        checking = true;
        check(context, listener);
    }

    public static void check(final Context context, final Listener listener) {
        checking = true;
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                Release release = null;
                try {
                    release = find(app);
                } catch (Exception e) {
                    AppLog.w(TAG, "update check failed: " + e);
                }
                latest = release;
                final Release result = release;
                post(new Runnable() {
                    @Override
                    public void run() {
                        listener.onResult(result);
                    }
                });
                checking = false;
                lastCheckAt = System.currentTimeMillis();
            }
        }, "yalda-update").start();
    }

    private static Release find(Context context) throws Exception {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(API).openConnection(proxy(context));
            try {
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "YaldaVPN");
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                    throw new IllegalStateException("GitHub HTTP " + conn.getResponseCode());
                }
                StringBuilder body = new StringBuilder();
                InputStream input = conn.getInputStream();
                try {
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = input.read(chunk)) != -1) {
                        body.append(new String(chunk, 0, n, "UTF-8"));
                        if (body.length() > 512 * 1024) {
                            break;
                        }
                    }
                } finally {
                    input.close();
                }
                return parse(body.toString(), BuildConfig.VERSION_NAME, java.util.Arrays.asList(
                        android.os.Build.SUPPORTED_ABIS));
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            AppLog.w(TAG, "GitHub API update check failed: " + e);
            return findFromVersionFile(context);
        }
    }

    /** Fallback when the GitHub API is unreachable: read a plain version file on raw.githubusercontent.com. */
    private static Release findFromVersionFile(Context context) throws Exception {
        String versionUrl = "https://raw.githubusercontent.com/FossilizedProgrammer/yalda-vpn/master/version.txt";
        HttpURLConnection conn = (HttpURLConnection) new URL(versionUrl).openConnection(proxy(context));
        try {
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "YaldaVPN");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException("version file HTTP " + conn.getResponseCode());
            }
            StringBuilder body = new StringBuilder();
            InputStream input = conn.getInputStream();
            try {
                byte[] chunk = new byte[256];
                int n;
                while ((n = input.read(chunk)) != -1) {
                    body.append(new String(chunk, 0, n, "UTF-8"));
                    if (body.length() > 64) {
                        break;
                    }
                }
            } finally {
                input.close();
            }
            String text = body.toString().trim();
            Matcher matcher = VERSION.matcher(text);
            if (!matcher.find()) {
                throw new IllegalStateException("no version in version file");
            }
            String version = matcher.group(0);
            if (compare(version, BuildConfig.VERSION_NAME) <= 0) {
                return null;
            }
            String abi = chooseAbi(java.util.Arrays.asList(android.os.Build.SUPPORTED_ABIS));
            String file = "YaldaVPN-" + version + "-" + abi + ".apk";
            String url = "https://github.com/" + REPO + "/releases/download/v" + version + "/" + file;
            return new Release(version, file, url, 0L);
        } finally {
            conn.disconnect();
        }
    }

    private static String chooseAbi(java.util.List<String> supported) {
        if (supported.contains("arm64-v8a")) {
            return "arm64-v8a";
        }
        if (supported.contains("armeabi-v7a")) {
            return "armeabi-v7a";
        }
        return "universal";
    }

    /** Picks the newest APK asset that runs on this phone and is newer than the running app. */
    static Release parse(String json, String running, java.util.List<String> abis) throws Exception {
        JSONObject release = new JSONObject(json);
        if (release.optBoolean("draft")) {
            return null;
        }
        String tag = release.optString("tag_name", "").trim();
        Matcher tagVersion = VERSION.matcher(tag);
        if (!tagVersion.find()) {
            return null;
        }
        JSONArray assets = release.optJSONArray("assets");
        if (assets == null) {
            return null;
        }
        Release best = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!"uploaded".equals(asset.optString("state"))) {
                continue;
            }
            Matcher match = APK.matcher(asset.optString("name", ""));
            if (!match.matches()) {
                continue;
            }
            String version = match.group(1);
            String abi = match.group(2);
            if (!compatible(abi, abis) || compare(version, running) <= 0) {
                continue;
            }
            String url = asset.optString("browser_download_url", "");
            if (!url.startsWith("https://github.com/" + REPO + "/releases/download/")) {
                continue;
            }
            long size = asset.optLong("size", 0L);
            if (size <= 0L || size > MAX_BYTES) {
                continue;
            }
            boolean exact = !"universal".equals(abi);
            boolean bestUniversal = best != null && best.file.contains("universal");
            if (best == null || compare(version, best.version) > 0
                    || (compare(version, best.version) == 0 && exact && bestUniversal)) {
                best = new Release(version, asset.optString("name"), url, size);
            }
        }
        return best;
    }

    private static boolean compatible(String abi, java.util.List<String> supported) {
        if (supported.contains(abi)) {
            return true;
        }
        return "universal".equals(abi)
                && (supported.contains("arm64-v8a") || supported.contains("armeabi-v7a"));
    }

    static int compare(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            long l = i < a.length ? parseLong(a[i]) : 0L;
            long r = i < b.length ? parseLong(b[i]) : 0L;
            if (l != r) {
                return l < r ? -1 : 1;
            }
        }
        return 0;
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private static File updateFile(Context context) {
        return new File(context.getCacheDir(), "YaldaVPN-update.apk");
    }

    /** True when the APK for this release is already on the phone. */
    public static boolean isDownloaded(Context context, Release release) {
        File file = updateFile(context);
        if (release == null || !file.exists()) {
            return false;
        }
        if (release.size <= 0L) {
            return file.length() > 0L;
        }
        return file.length() == release.size;
    }

    public static void download(final Context context, final Release release,
                                final Progress progress) {
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                File target = updateFile(app);
                File temp = new File(target.getAbsolutePath() + ".tmp");
                boolean ok = false;
                HttpURLConnection conn = null;
                InputStream input = null;
                FileOutputStream out = null;
                try {
                    conn = (HttpURLConnection) new URL(release.url).openConnection(proxy(app));
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("User-Agent", "YaldaVPN");
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        throw new IllegalStateException("HTTP " + code);
                    }
                    input = conn.getInputStream();
                    long contentLength = conn.getContentLengthLong();
                    out = new FileOutputStream(temp);
                    byte[] chunk = new byte[32768];
                    int n;
                    long total = 0L;
                    int lastPercent = -1;
                    while ((n = input.read(chunk)) != -1) {
                        total += n;
                        if (total > MAX_BYTES) {
                            throw new IllegalStateException("APK is too large");
                        }
                        out.write(chunk, 0, n);
                        if (progress != null && contentLength > 0L) {
                            int percent = (int) ((total * 100L) / contentLength);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                final int p = percent;
                                post(new Runnable() {
                                    @Override
                                    public void run() {
                                        progress.onProgress(p);
                                    }
                                });
                            }
                        } else if (progress != null) {
                            post(new Runnable() {
                                @Override
                                public void run() {
                                    progress.onProgress(-1);
                                }
                            });
                        }
                    }
                    out.flush();
                    out.close();
                    out = null;
                    if (target.exists()) {
                        target.delete();
                    }
                    if (!temp.renameTo(target)) {
                        throw new IllegalStateException("Could not save the APK");
                    }
                    ok = target.length() > 0L;
                    AppLog.d(TAG, "update downloaded: " + target.length() + " bytes");
                } catch (Exception e) {
                    AppLog.w(TAG, "update download failed: " + e);
                } finally {
                    if (out != null) {
                        try {
                            out.close();
                        } catch (Exception ignored) {
                        }
                    }
                    if (input != null) {
                        try {
                            input.close();
                        } catch (Exception ignored) {
                        }
                    }
                    if (conn != null) {
                        conn.disconnect();
                    }
                    if (!ok) {
                        temp.delete();
                    }
                }
                final boolean done = ok;
                final File file = target;
                post(new Runnable() {
                    @Override
                    public void run() {
                        progress.onDone(done, file);
                    }
                });
            }
        }, "yalda-update-download").start();
    }

    /** Hands the APK to the Android installer. */
    public static void install(Context context, File file) {
        Uri uri = Uri.parse("content://" + ApkProvider.AUTHORITY + "/" + file.getName());
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /** The tunnel carries the request in VPN mode; in proxy mode it goes through the local port. */
    static Proxy proxy(Context context) {
        if (Settings.isProxyMode(context)) {
            return new Proxy(Proxy.Type.HTTP,
                    new InetSocketAddress("127.0.0.1", Settings.httpPort(context)));
        }
        return Proxy.NO_PROXY;
    }

    private static void post(Runnable runnable) {
        new Handler(Looper.getMainLooper()).post(runnable);
    }

}
