package com.yalda.vpn;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Checks that a node really moves data and opens YouTube and Facebook.
 * A good ping alone is not enough: a node can answer pings and still download
 * nothing. The check goes through the core's local HTTP proxy, so it measures
 * the node and not the phone's own connection.
 */
public final class NodeCheck {
    private static final String TAG = "YaldaVpn";

    /** A node must download at least this many kilobytes per second to be usable. */
    static final int MIN_KB_PER_SEC = 40;
    private static final long MAX_BYTES = 1000000L;
    private static final int SPEED_BUDGET_MS = 4000;
    private static final int SITE_TIMEOUT_MS = 8000;
    private static final String YOUTUBE_URL = "https://www.youtube.com/generate_204";
    /** Facebook answers on several hosts; one of them is enough. */
    private static final String[] FACEBOOK_URLS = new String[] {
            "https://www.facebook.com/",
            "https://m.facebook.com/"
    };
    /** Speed endpoints, tried in order; the fastest answer wins. */
    private static final String[] SPEED_URLS = new String[] {
            "https://speed.cloudflare.com/__down?bytes=1000000",
            "https://cachefly.cachefly.net/1mb.test",
            "https://proof.ovh.net/files/1Mb.dat"
    };

    private NodeCheck() {}

    public static final class Result {
        public final int kbPerSec;
        public final boolean youtubeOk;
        public final boolean facebookOk;

        Result(int kbPerSec, boolean youtubeOk, boolean facebookOk) {
            this.kbPerSec = kbPerSec;
            this.youtubeOk = youtubeOk;
            this.facebookOk = facebookOk;
        }

        public boolean usable() {
            return kbPerSec >= MIN_KB_PER_SEC && youtubeOk && facebookOk;
        }

        public String describe() {
            return kbPerSec + " KB/s, youtube=" + youtubeOk + ", facebook=" + facebookOk;
        }
    }

    /** Runs the speed and site checks in parallel through the local HTTP proxy. */
    public static Result test(int httpPort) {
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<Integer> speed = pool.submit(new Callable<Integer>() {
                @Override
                public Integer call() {
                    return bestSpeed(httpPort);
                }
            });
            Future<Boolean> youtube = pool.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return anySiteOk(httpPort, new String[] { YOUTUBE_URL });
                }
            });
            Future<Boolean> facebook = pool.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return anySiteOk(httpPort, FACEBOOK_URLS);
                }
            });
            int kb = get(speed, 0);
            boolean yt = get(youtube, false);
            boolean fb = get(facebook, false);
            Result result = new Result(kb, yt, fb);
            AppLog.d(TAG, "node check: " + result.describe());
            return result;
        } finally {
            pool.shutdownNow();
        }
    }

    private static <T> T get(Future<T> future, T fallback) {
        try {
            // The speed check may try every endpoint one after another.
            return future.get(SPEED_BUDGET_MS * 3L + 4000L, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static Proxy proxyFor(int httpPort) {
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", httpPort));
    }

    private static int bestSpeed(int httpPort) {
        int best = 0;
        for (String url : SPEED_URLS) {
            best = Math.max(best, measureSpeed(httpPort, url));
            if (best >= MIN_KB_PER_SEC) {
                break;
            }
        }
        return best;
    }

    /** Bytes per second of a download through the node, in kilobytes per second. */
    private static int measureSpeed(int httpPort, String urlStr) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection(proxyFor(httpPort));
            conn.setConnectTimeout(SPEED_BUDGET_MS);
            conn.setReadTimeout(SPEED_BUDGET_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "YaldaVPN/1.2");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return 0;
            }
            in = conn.getInputStream();
            long start = System.currentTimeMillis();
            byte[] buf = new byte[16384];
            long total = 0;
            while (total < MAX_BYTES) {
                if (System.currentTimeMillis() - start >= SPEED_BUDGET_MS) {
                    break;
                }
                int n = in.read(buf);
                if (n <= 0) {
                    break;
                }
                total += n;
            }
            long ms = Math.max(1L, System.currentTimeMillis() - start);
            return (int) (total / 1024L * 1000L / ms);
        } catch (Exception e) {
            AppLog.w(TAG, "speed test failed " + urlStr + ": " + e);
            return 0;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static boolean anySiteOk(int httpPort, String[] urls) {
        for (String url : urls) {
            if (siteOk(httpPort, url)) {
                return true;
            }
        }
        return false;
    }

    private static boolean siteOk(int httpPort, String urlStr) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection(proxyFor(httpPort));
            conn.setConnectTimeout(SITE_TIMEOUT_MS);
            conn.setReadTimeout(SITE_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
            int code = conn.getResponseCode();
            AppLog.d(TAG, "node check " + urlStr + " -> " + code);
            if (code < 200 || code >= 400) {
                return false;
            }
            in = conn.getInputStream();
            byte[] buf = new byte[256];
            in.read(buf);
            return true;
        } catch (Exception e) {
            AppLog.w(TAG, "node check failed " + urlStr + ": " + e);
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
