package com.yalda.vpn;

import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;

/** Finds the public IP address seen by the internet while connected. */
public final class IpLookup {
    private static final String TAG = "YaldaVpn";
    private static final String[] ENDPOINTS = new String[] {
            "https://api.ipify.org",
            "https://checkip.amazonaws.com"
    };

    private IpLookup() {}

    /** Returns the public IP, or null. In proxy mode the lookup goes through the local HTTP proxy. */
    public static String fetch(boolean proxyMode, int httpPort) {
        Proxy proxy = proxyMode
                ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", httpPort))
                : Proxy.NO_PROXY;
        for (String endpoint : ENDPOINTS) {
            String ip = tryFetch(endpoint, proxy);
            if (ip != null) {
                return ip;
            }
        }
        return null;
    }

    private static String tryFetch(String endpoint, Proxy proxy) {
        HttpURLConnection conn = null;
        InputStream input = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection(proxy);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "YaldaVPN/1.1");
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
                if (buffer.size() > 512) {
                    break;
                }
            }
            String text = buffer.toString("UTF-8").trim();
            if (text.isEmpty() || text.length() > 64 || text.contains("<")) {
                return null;
            }
            Log.d(TAG, "public IP: " + text);
            return text;
        } catch (Exception e) {
            Log.w(TAG, "IP lookup failed " + endpoint + ": " + e);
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
}
