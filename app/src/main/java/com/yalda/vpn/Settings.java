package com.yalda.vpn;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Stored user choices. Default language is English, default mode is VPN. */
public final class Settings {
    private static final String PREFS = "yalda_state";
    private static final String DISABLED_URLS_KEY = "disabled_profile_urls";

    public static final String[] DEFAULT_URLS = new String[] {
            "https://raw.githubusercontent.com/rekt0ro/ProxyRift/main/subscriptions/light-clash.yaml",
            "https://thordata.github.io/awesome-free-proxy-list/data/clash/all.yaml",
            "https://raw.githubusercontent.com/looomix/Node-Configs/main/configs/clash/fast.yaml",
            "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml",
            "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml",
            "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml",
            "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml",
            "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml"
    };

    /** The default list shipped before the new addresses were added. */
    private static final String[] PREVIOUS_DEFAULT_URLS = new String[] {
            "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml",
            "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml",
            "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml",
            "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml",
            "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml"
    };

    /** The order before the first and third URLs were swapped, kept for stored lists. */
    private static final String[] OLD_URLS = new String[] {
            "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml",
            "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml",
            "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml",
            "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml",
            "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml"
    };

    public static final int MIN_PORT = 1024;
    public static final int MAX_PORT = 65535;
    public static final int DEFAULT_SOCKS_PORT = 1080;
    public static final int DEFAULT_HTTP_PORT = 8080;

    private Settings() {}

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String language(Context context) {
        String code = prefs(context).getString("lang", "en");
        if (code == null || code.isEmpty()) {
            return "en";
        }
        return code;
    }

    public static void setLanguage(Context context, String code) {
        prefs(context).edit().putString("lang", code).apply();
    }

    public static boolean isProxyMode(Context context) {
        return "proxy".equals(prefs(context).getString("mode", "vpn"));
    }

    public static void setProxyMode(Context context, boolean proxy) {
        prefs(context).edit().putString("mode", proxy ? "proxy" : "vpn").apply();
    }

    public static boolean autoReconnect(Context context) {
        return prefs(context).getBoolean("auto_reconnect", false);
    }

    public static void setAutoReconnect(Context context, boolean value) {
        prefs(context).edit().putBoolean("auto_reconnect", value).apply();
    }

    public static boolean killSwitch(Context context) {
        return prefs(context).getBoolean("kill_switch", false);
    }

    public static void setKillSwitch(Context context, boolean value) {
        prefs(context).edit().putBoolean("kill_switch", value).apply();
    }

    public static boolean splitEnabled(Context context) {
        return prefs(context).getBoolean("split_enabled", false);
    }

    public static void setSplitEnabled(Context context, boolean value) {
        prefs(context).edit().putBoolean("split_enabled", value).apply();
    }

    public static Set<String> splitApps(Context context) {
        Set<String> stored = prefs(context).getStringSet("split_apps", null);
        if (stored == null) {
            return new HashSet<String>();
        }
        return new HashSet<String>(stored);
    }

    public static void setSplitApps(Context context, Set<String> apps) {
        prefs(context).edit().putStringSet("split_apps", new HashSet<String>(apps)).apply();
    }

    public static boolean muteConnectSound(Context context) {
        return prefs(context).getBoolean("mute_connect_sound", false);
    }

    public static void setMuteConnectSound(Context context, boolean value) {
        prefs(context).edit().putBoolean("mute_connect_sound", value).apply();
    }

    public static boolean shareLan(Context context) {
        return prefs(context).getBoolean("share_lan", false);
    }

    public static void setShareLan(Context context, boolean value) {
        prefs(context).edit().putBoolean("share_lan", value).apply();
    }

    public static int socksPort(Context context) {
        return clampPort(prefs(context).getInt("socks_port", DEFAULT_SOCKS_PORT), DEFAULT_SOCKS_PORT);
    }

    public static int httpPort(Context context) {
        return clampPort(prefs(context).getInt("http_port", DEFAULT_HTTP_PORT), DEFAULT_HTTP_PORT);
    }

    public static void setPorts(Context context, int socks, int http) {
        prefs(context).edit()
                .putInt("socks_port", clampPort(socks, DEFAULT_SOCKS_PORT))
                .putInt("http_port", clampPort(http, DEFAULT_HTTP_PORT))
                .apply();
    }

    private static int clampPort(int value, int fallback) {
        return value < MIN_PORT || value > MAX_PORT ? fallback : value;
    }

    /** All profile URLs, including the ones the user unchecked. */
    public static ArrayList<String> profileUrls(Context context) {
        String stored = prefs(context).getString("profile_urls", null);
        ArrayList<String> result = new ArrayList<String>();
        if (stored == null) {
            result.addAll(Arrays.asList(DEFAULT_URLS));
            return result;
        }
        if (stored.equals(join(OLD_URLS)) || stored.equals(join(PREVIOUS_DEFAULT_URLS))) {
            saveProfileUrls(context, Arrays.asList(DEFAULT_URLS));
            result.addAll(Arrays.asList(DEFAULT_URLS));
            return result;
        }
        for (String line : stored.split("\n")) {
            String url = line.trim();
            if (!url.isEmpty() && !result.contains(url)) {
                result.add(url);
            }
        }
        return result;
    }

    /** Profile URLs the user did not uncheck; only these are used to find nodes. */
    public static ArrayList<String> enabledProfileUrls(Context context) {
        ArrayList<String> result = new ArrayList<String>();
        Set<String> disabled = disabledProfileUrls(context);
        for (String url : profileUrls(context)) {
            if (!disabled.contains(url)) {
                result.add(url);
            }
        }
        return result;
    }

    private static Set<String> disabledProfileUrls(Context context) {
        Set<String> stored = prefs(context).getStringSet(DISABLED_URLS_KEY, null);
        if (stored == null) {
            return new HashSet<String>();
        }
        return new HashSet<String>(stored);
    }

    /** A URL is enabled unless the user unchecked it. */
    public static boolean isProfileUrlEnabled(Context context, String url) {
        return !disabledProfileUrls(context).contains(url);
    }

    public static void setProfileUrlEnabled(Context context, String url, boolean enabled) {
        if (url == null) {
            return;
        }
        Set<String> disabled = disabledProfileUrls(context);
        if (enabled) {
            disabled.remove(url);
        } else {
            disabled.add(url);
        }
        prefs(context).edit().putStringSet(DISABLED_URLS_KEY, disabled).apply();
    }

    private static String join(String[] urls) {
        StringBuilder out = new StringBuilder();
        for (String url : urls) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(url);
        }
        return out.toString();
    }

    public static void saveProfileUrls(Context context, List<String> urls) {
        StringBuilder out = new StringBuilder();
        Set<String> kept = new HashSet<String>();
        for (String url : urls) {
            String clean = url == null ? "" : url.trim();
            if (clean.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(clean);
            kept.add(clean);
        }
        Set<String> disabled = disabledProfileUrls(context);
        disabled.retainAll(kept);
        prefs(context).edit()
                .putString("profile_urls", out.toString())
                .putStringSet(DISABLED_URLS_KEY, disabled)
                .apply();
    }

    public static void resetProfileUrls(Context context) {
        prefs(context).edit().remove(DISABLED_URLS_KEY).apply();
        saveProfileUrls(context, Arrays.asList(DEFAULT_URLS));
    }

    /** IPv4 address of the active network on this phone, or null when there is none. */
    public static String lanAddress(Context context) {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return null;
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return null;
            }
            LinkProperties link = cm.getLinkProperties(active);
            if (link == null) {
                return null;
            }
            for (LinkAddress address : link.getLinkAddresses()) {
                InetAddress inet = address.getAddress();
                if (inet instanceof Inet4Address && !inet.isLoopbackAddress()) {
                    return inet.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
