package com.yalda.vpn;

import android.util.Log;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public final class NetworkCheck {
    private static final String TAG = "YaldaVpn";

    public static final class Result {
        public final boolean youtubeOk;
        public final boolean facebookOk;
        public final String message;

        Result(boolean youtubeOk, boolean facebookOk, String message) {
            this.youtubeOk = youtubeOk;
            this.facebookOk = facebookOk;
            this.message = message;
        }
    }

    public interface Callback {
        void onResult(boolean youtubeOk, boolean facebookOk, String msg);
    }

    private NetworkCheck() {}

    public static Result checkNow() {
        boolean yt = probe("https://www.youtube.com/generate_204");
        boolean fb = probe("https://www.facebook.com/");
        String msg = "YouTube: " + (yt ? "OK" : "FAIL") + ", Facebook: " + (fb ? "OK" : "FAIL");
        AppLog.d(TAG, msg);
        return new Result(yt, fb, msg);
    }

    public static void check(final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                Result result = checkNow();
                cb.onResult(result.youtubeOk, result.facebookOk, result.message);
            }
        }, "yalda-check").start();
    }

    private static boolean probe(String urlStr) {
        HttpURLConnection conn = null;
        InputStream stream = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 YaldaVPN");
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            AppLog.d(TAG, "probe " + urlStr + " -> " + code);
            if (code >= 200 && code < 400) {
                stream = conn.getInputStream();
                byte[] buf = new byte[256];
                stream.read(buf);
                return true;
            }
            return false;
        } catch (Exception e) {
            AppLog.e(TAG, "probe failed " + urlStr + ": " + e);
            return false;
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (Exception ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
