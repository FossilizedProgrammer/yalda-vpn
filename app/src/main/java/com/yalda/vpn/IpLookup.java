package com.yalda.vpn;

import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.Locale;
import org.json.JSONObject;

/** Finds the public IP address seen by the internet, and the country it belongs to. */
public final class IpLookup {
    private static final String TAG = "YaldaVpn";
    private static final String[] ENDPOINTS = new String[] {
            "https://ipwho.is/?fields=success,ip,country,country_code",
            "https://ipapi.co/json/"
    };

    private IpLookup() {}

    /** What the internet sees: the address and the country name in the app language. */
    public static final class Info {
        public final String ip;
        public final String country;

        Info(String ip, String country) {
            this.ip = ip;
            this.country = country;
        }
    }

    /** Returns the public address and country, or null. In proxy mode the lookup goes through the local HTTP proxy. */
    public static Info fetch(boolean proxyMode, int httpPort) {
        Proxy proxy = proxyMode
                ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", httpPort))
                : Proxy.NO_PROXY;
        for (String endpoint : ENDPOINTS) {
            Info info = tryFetch(endpoint, proxy);
            if (info != null) {
                return info;
            }
        }
        return null;
    }

    private static Info tryFetch(String endpoint, Proxy proxy) {
        HttpURLConnection conn = null;
        InputStream input = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection(proxy);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "YaldaVPN/1.2");
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            input = conn.getInputStream();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[256];
            int n;
            while ((n = input.read(chunk)) != -1) {
                buffer.write(chunk, 0, n);
                if (buffer.size() > 4096) {
                    break;
                }
            }
            String text = buffer.toString("UTF-8").trim();
            if (text.isEmpty() || text.contains("<")) {
                return null;
            }
            JSONObject json = new JSONObject(text);
            String ip = json.optString("ip", "").trim();
            if (ip.isEmpty() || ip.length() > 64) {
                return null;
            }
            String country = nameOf(json.optString("country_code", "").trim(),
                    json.optString("country", json.optString("country_name", "")).trim());
            AppLog.d(TAG, "public IP: " + ip + " " + country);
            return new Info(ip, country.isEmpty() ? null : country);
        } catch (Exception e) {
            AppLog.w(TAG, "IP lookup failed " + endpoint + ": " + e);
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

    /** The country name in the app language; the English name is the fallback. */
    private static String nameOf(String code, String fallback) {
        if (code.length() == 2) {
            String local = new Locale("", code.toUpperCase(Locale.US)).getDisplayCountry(Locale.getDefault());
            if (local != null && !local.isEmpty() && !local.equals(code)) {
                return local;
            }
        }
        return fallback;
    }
}
