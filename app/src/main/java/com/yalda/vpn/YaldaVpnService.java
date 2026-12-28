package com.yalda.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class YaldaVpnService extends VpnService {
    private static final String TAG = "YaldaVpn";
    public static final String ACTION_CONNECT = "com.yalda.vpn.action.CONNECT";
    public static final String ACTION_DISCONNECT = "com.yalda.vpn.action.DISCONNECT";
    public static final String ACTION_SKIP_NODE = "com.yalda.vpn.action.SKIP_NODE";
    public static final String ACTION_SKIP_PROFILE = "com.yalda.vpn.action.SKIP_PROFILE";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_URLS = "urls";
    public static final String BROADCAST_STATE = "com.yalda.vpn.STATE";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_DETAIL = "detail";
    public static final String EXTRA_YT = "yt";
    public static final String EXTRA_FB = "fb";

    public static final String STATE_DISCONNECTED = "disconnected";
    public static final String STATE_CONNECTING = "connecting";
    public static final String STATE_CONNECTED = "connected";
    public static final String STATE_ERROR = "error";

    private static final String PREFS = "yalda_state";
    private static final String CHANNEL_ID = "yalda_vpn_status";
    private static final int NOTIFICATION_ID = 1001;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Map<Integer, String> packageCache = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    private static volatile boolean running;
    private CoreClient client;
    private volatile boolean wantConnected;
    private volatile boolean tunActive;
    private volatile boolean connectedNow;
    private volatile int healthFailures;
    private volatile long lastReconnectAt;
    private volatile long lastProbeMs;
    private java.util.concurrent.ScheduledExecutorService watchdog;
    private long lastWatchdogRun;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private SharedPreferences prefs;

    public static boolean isRunning() {
        return running;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        connectivity = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        createChannel();
        ProfileUpdater.schedule(this);
        startWatchdog();
    }

    /** Checks the tunnel while connected and reconnects after a drop when auto reconnect is on. */
    private void startWatchdog() {
        try {
            watchdog = Executors.newSingleThreadScheduledExecutor();
            watchdog.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    try {
                        watchdogTick();
                    } catch (Throwable t) {
                        AppLog.w(TAG, "watchdog error: " + t);
                    }
                }
            }, 20, 20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            AppLog.w(TAG, "watchdog start failed: " + e);
        }
    }

    private void watchdogTick() {
        if (!connectedNow || !wantConnected) {
            healthFailures = 0;
            return;
        }
        if (Settings.isProxyMode(this) || !Settings.autoReconnect(this)) {
            healthFailures = 0;
            return;
        }
        if (!prefs.getBoolean("wanted", false)) {
            healthFailures = 0;
            return;
        }
        boolean ok = probeTunnel();
        long latency = lastProbeMs;
        if (ok && latency <= 6000L) {
            healthFailures = 0;
            return;
        }
        healthFailures++;
        AppLog.w(TAG, "tunnel health check failed or slow (" + healthFailures
                + "): ok=" + ok + ", latency=" + latency + "ms");
        if (healthFailures >= 2) {
            healthFailures = 0;
            markBadNode(prefs == null ? "" : prefs.getString("last_node", ""));
            scheduleReconnect(ok ? "slow node" : "health check");
        }
    }

    private boolean probeTunnel() {
        java.net.HttpURLConnection conn = null;
        InputStream input = null;
        long started = System.currentTimeMillis();
        boolean ok = false;
        try {
            java.net.URL url = new java.net.URL("https://www.gstatic.com/generate_204");
            conn = (java.net.HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "YaldaVPN/1.1");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 400) {
                input = conn.getInputStream();
                byte[] buf = new byte[64];
                input.read(buf);
                ok = true;
                return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        } finally {
            lastProbeMs = System.currentTimeMillis() - started;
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

    /** Reconnects after an unexpected drop. Never runs after a manual disconnect. */
    private void scheduleReconnect(String reason) {
        if (!Settings.autoReconnect(this) || !prefs.getBoolean("wanted", false)) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (lock) {
            if (now - lastReconnectAt < 8000L) {
                return;
            }
            lastReconnectAt = now;
        }
        AppLog.d(TAG, "auto reconnect: " + reason);
        wantConnected = true;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                cleanup(false);
                if (!prefs.getBoolean("wanted", false) || !wantConnected) {
                    return;
                }
                startForegroundCompat(getString(R.string.notification_connecting));
                updateState(STATE_CONNECTING, getString(R.string.detail_reconnecting));
                connect(new ArrayList<>(Settings.enabledProfileUrls(YaldaVpnService.this)));
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_DISCONNECT.equals(action)) {
            wantConnected = false;
            if (connectedNow && lastProbeMs > 4000L && prefs != null) {
                markBadNode(prefs.getString("last_node", ""));
            }
            prefs.edit().putBoolean("wanted", false).apply();
            startForegroundCompat(getString(R.string.notification_connecting));
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    cleanup();
                    finishService();
                }
            });
            return START_NOT_STICKY;
        }

        if (ACTION_SKIP_NODE.equals(action)) {
            wantConnected = true;
            if (prefs != null) {
                prefs.edit().putBoolean("wanted", true).apply();
            }
            startForegroundCompat(getString(R.string.notification_connecting));
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    if (prefs != null) {
                        markBadNode(prefs.getString("last_node", ""));
                    }
                    cleanup(false);
                    if (!wantConnected) {
                        return;
                    }
                    updateState(STATE_CONNECTING, getString(R.string.detail_finding_node));
                    connect(new ArrayList<String>(Settings.enabledProfileUrls(YaldaVpnService.this)));
                }
            });
            return START_NOT_STICKY;
        }

        if (ACTION_SKIP_PROFILE.equals(action)) {
            wantConnected = true;
            if (prefs != null) {
                prefs.edit().putBoolean("wanted", true).apply();
            }
            startForegroundCompat(getString(R.string.notification_connecting));
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    if (prefs != null) {
                        markBadProfile(prefs.getString("profile_url", ""));
                    }
                    cleanup(false);
                    if (!wantConnected) {
                        return;
                    }
                    updateState(STATE_CONNECTING, getString(R.string.detail_downloading));
                    connect(new ArrayList<String>(Settings.enabledProfileUrls(YaldaVpnService.this)));
                }
            });
            return START_NOT_STICKY;
        }

        final String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        ArrayList<String> urls = intent == null ? null : intent.getStringArrayListExtra(EXTRA_URLS);
        if (urls == null && url != null) {
            urls = new ArrayList<>();
            urls.add(url);
        }
        final ArrayList<String> finalUrls = urls;
        if (ACTION_CONNECT.equals(action) || finalUrls != null) {
            wantConnected = true;
            prefs.edit().putBoolean("wanted", true).apply();
            startForegroundCompat(getString(R.string.notification_connecting));
            updateState(STATE_CONNECTING, getString(R.string.detail_preparing));
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    connect(finalUrls);
                }
            });
        }
        return START_NOT_STICKY;
    }

    private String lastAttemptError;

    /** A profile younger than this is used as-is; an older one is updated first. */
    private static final long PROFILE_MAX_AGE_MS = 6L * 60L * 60L * 1000L;

    private void connect(ArrayList<String> urls) {
        if (!wantConnected) {
            return;
        }
        cleanup(false);
        ensureGeoData();
        File profile = YamlFetcher.profileFile(this);
        lastAttemptError = null;
        if (urls == null) {
            urls = new ArrayList<>();
        }
        java.util.Set<String> bad = badProfiles();
        ArrayList<String> usableUrls = new ArrayList<String>();
        for (String u : urls) {
            if (u == null || u.trim().isEmpty()) {
                continue;
            }
            if (bad.contains(u.trim())) {
                continue;
            }
            usableUrls.add(u);
        }
        if (usableUrls.isEmpty()) {
            usableUrls = urls;
        }
        urls = usableUrls;
        long fetchedAt = prefs.getLong("fetched_at", 0L);
        boolean pending = prefs.getBoolean("update_pending", false);
        boolean hasProfile = profile.exists() && profile.length() > 32;
        String savedSha = prefs.getString("profile_sha", "");
        String savedUrl = prefs.getString("profile_url", "");
        // A local YAML file is re-read on every connect so its latest content is used.
        boolean fresh = hasProfile && fetchedAt > 0L && !savedSha.isEmpty()
                && !YamlFetcher.isLocalSource(savedUrl)
                && System.currentTimeMillis() - fetchedAt < PROFILE_MAX_AGE_MS
                && !bad.contains(savedUrl);
        if (fresh && !pending) {
            AppLog.d(TAG, "profile is fresh; connecting without update");
            updateState(STATE_CONNECTING, getString(R.string.detail_applying));
            if (tryConnect(profile)) {
                return;
            }
            cleanup(false);
        } else if (pending) {
            AppLog.d(TAG, "profile changed on the server; updating first");
        }
        if (!wantConnected) {
            return;
        }
        updateState(STATE_CONNECTING, getString(R.string.detail_downloading));
        for (String url : urls) {
            if (!wantConnected) {
                return;
            }
            if (url == null || url.trim().isEmpty()) {
                continue;
            }
            try {
                long size = YamlFetcher.fetchToFile(url.trim(), profile);
                String hash = ProfileUpdater.hashFile(profile);
                prefs.edit().putLong("fetched_at", System.currentTimeMillis())
                        .putString("profile_sha", hash)
                        .putString("profile_url", url.trim())
                        .putBoolean("update_pending", false)
                        .apply();
                AppLog.d(TAG, "profile downloaded from " + url + ": " + size);
            } catch (Exception e) {
                AppLog.w(TAG, "profile download failed " + url + ": " + e);
                lastAttemptError = describe(e);
                continue;
            }
            if (!wantConnected) {
                return;
            }
            if (tryConnect(profile)) {
                return;
            }
            cleanup(false);
        }
        if (wantConnected && profile.exists() && profile.length() > 32) {
            AppLog.d(TAG, "trying the saved profile");
            if (tryConnect(profile)) {
                return;
            }
            cleanup(false);
        }
        if (!wantConnected) {
            return;
        }
        updateState(STATE_ERROR, getString(R.string.error_connect));
        finishService();
    }

    /** Applies one profile, starts the tunnel, and checks YouTube and Facebook internally. */
    private boolean tryConnect(File profile) {
        CoreClient core = null;
        try {
            if (Mobile.loadError != null) {
                throw new IllegalStateException("Native library missing: " + Mobile.loadError);
            }
            prepareProfile(profile);
            if (!wantConnected) {
                return false;
            }
            updateState(STATE_CONNECTING, getString(R.string.detail_applying));
            core = new CoreClient();
            core.start(getFilesDir().getAbsolutePath(), Build.VERSION.SDK_INT);
            synchronized (lock) {
                if (!wantConnected) {
                    core.close();
                    return false;
                }
                client = core;
            }

            JSONObject whole = new JSONObject();
            whole.put("path", profile.getAbsolutePath());
            JSONObject source = new JSONObject();
            source.put("whole", whole);
            JSONObject apply = new JSONObject();
            apply.put("source", source);
            JSONObject applied = core.call("config.apply", apply, 120000);
            JSONArray warnings = applied.optJSONArray("warnings");
            if (warnings != null && warnings.length() > 0) {
                AppLog.w(TAG, "config warnings: " + warnings);
            }
            if (!wantConnected) {
                return false;
            }

            try {
                JSONObject patch = new JSONObject();
                patch.put("allowLan", Settings.shareLan(this));
                patch.put("logLevel", "warning");
                core.call("config.patch", patch, 15000);
            } catch (Exception e) {
                AppLog.w(TAG, "config.patch failed: " + e);
            }

            sendNetworkUpdate(core, true);

            core.call("engine.start", new JSONObject(), 30000);
            if (!wantConnected) {
                return false;
            }

            updateState(STATE_CONNECTING, getString(R.string.detail_finding_node));
            String node = autoSelectNode(core);
            if (node != null) {
                AppLog.d(TAG, "selected node: " + node);
            } else {
                AppLog.w(TAG, "no working node found, using the profile default");
            }
            if (!wantConnected) {
                return false;
            }

            if (Settings.isProxyMode(this)) {
                if (node == null) {
                    lastAttemptError = getString(R.string.error_connect);
                    AppLog.w(TAG, "proxy mode: no working node");
                    return false;
                }
                registerNetworkCallback();
                markConnected(true);
                updateNotification(getString(R.string.notification_connected));
                AppLog.d(TAG, "proxy mode listening on socks=" + Settings.socksPort(this)
                        + ", http=" + Settings.httpPort(this));
                return true;
            }

            updateState(STATE_CONNECTING, getString(R.string.detail_starting_tunnel));
            VpnService.Builder builder = new Builder();
            builder.addAddress("172.19.0.1", 30);
            builder.addRoute("0.0.0.0", 0);
            builder.addDnsServer("172.19.0.2");
            builder.setMtu(1500);
            builder.setSession("Yalda VPN");
            builder.setBlocking(false);
            if (Settings.killSwitch(this)) {
                builder.setBlocking(true);
            }
            if (Settings.splitEnabled(this)) {
                Set<String> excluded = Settings.splitApps(this);
                for (String pkg : excluded) {
                    if (pkg == null || pkg.equals(getPackageName())) {
                        continue;
                    }
                    try {
                        builder.addDisallowedApplication(pkg);
                    } catch (Exception e) {
                        AppLog.w(TAG, "split tunneling skipped " + pkg + ": " + e.getMessage());
                    }
                }
                AppLog.d(TAG, "split tunneling excludes " + excluded.size() + " app(s)");
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false);
            }
            ParcelFileDescriptor pfd = builder.establish();
            if (pfd == null) {
                throw new IllegalStateException("VPN permission is missing");
            }
            int fd = pfd.detachFd();

            Mobile.setPlatformHost(new Host());
            long handle = Mobile.adoptFd(fd);
            if (handle == 0) {
                try {
                    ParcelFileDescriptor.adoptFd(fd).close();
                } catch (Exception ignored) {
                }
                Mobile.setPlatformHost(null);
                throw new IllegalStateException("Concord core is not ready");
            }
            JSONObject tunSource = new JSONObject();
            tunSource.put("kind", "inherited");
            tunSource.put("handle", handle);
            JSONObject tun = new JSONObject();
            tun.put("source", tunSource);
            tun.put("mtu", 1500);
            tun.put("address", new JSONArray().put("172.19.0.1/30"));
            tun.put("dns", new JSONArray().put("172.19.0.2"));
            core.call("tun.start", tun, 60000);
            synchronized (lock) {
                tunActive = true;
            }
            if (!wantConnected) {
                return false;
            }

            registerNetworkCallback();
            updateState(STATE_CONNECTING, getString(R.string.detail_checking));
            sleepQuietly(1500);
            if (!wantConnected) {
                return false;
            }
            NetworkCheck.Result result = NetworkCheck.checkNow();
            AppLog.d(TAG, "internal check: youtube=" + result.youtubeOk + ", facebook=" + result.facebookOk);
            if (!wantConnected) {
                return false;
            }
            if (!result.youtubeOk && !result.facebookOk) {
                lastAttemptError = getString(R.string.error_connect);
                AppLog.w(TAG, "internal check failed");
                markBadNode(node);
                return false;
            }
            markConnected(false);
            updateNotification(getString(R.string.notification_connected));
            return true;
        } catch (Throwable t) {
            AppLog.e(TAG, "connect attempt failed", t);
            lastAttemptError = describe(t);
            if (core != null) {
                synchronized (lock) {
                    if (client == null) {
                        try {
                            core.close();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            return false;
        }
    }

    /** Marks the tunnel up, shows the public IP when it is known, and resets retry counters. */
    private void markConnected(boolean proxyMode) {
        connectedNow = true;
        healthFailures = 0;
        IpLookup.Info info = IpLookup.fetch(proxyMode, Settings.httpPort(this));
        String detail;
        if (info != null && info.ip != null && !info.ip.isEmpty()) {
            prefs.edit()
                    .putString("last_ip", info.ip)
                    .putString("last_country", info.country == null ? "" : info.country)
                    .apply();
            detail = info.country == null || info.country.isEmpty()
                    ? getString(R.string.detail_connected_ip, info.ip)
                    : getString(R.string.detail_connected_ip_country, info.ip, info.country);
        } else {
            prefs.edit().remove("last_ip").remove("last_country").apply();
            detail = getString(R.string.detail_connected);
        }
        updateState(STATE_CONNECTED, detail);
    }

    /** Copies bundled geodata into the core home so profiles apply without internet downloads. */
    private void ensureGeoData() {
        copyGeoAsset("geo/geoip.metadb", "geoip.metadb");
        copyGeoAsset("geo/ASN.mmdb", "ASN.mmdb");
        copyGeoAsset("geo/geosite.dat", "GeoSite.dat");
    }

    private void copyGeoAsset(String asset, String name) {
        File target = new File(getFilesDir(), name);
        if (target.length() > 1024) {
            return;
        }
        InputStream input = null;
        FileOutputStream out = null;
        try {
            input = getAssets().open(asset);
            out = new FileOutputStream(target);
            byte[] buf = new byte[32768];
            int n;
            while ((n = input.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
            AppLog.d(TAG, "geo copied: " + name + " " + target.length());
        } catch (Exception e) {
            AppLog.w(TAG, "geo copy failed " + name + ": " + e);
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Replaces the profile's DNS section with one that resolves through the proxy. */
    private void prepareProfile(File profile) {
        try {
            byte[] raw = readAll(profile);
            String text = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            String group = findDnsGroup(text);
            String trimmed = text.trim();
            String output;
            if (trimmed.startsWith("{")) {
                JSONObject root = new JSONObject(trimmed);
                JSONObject dns = new JSONObject();
                dns.put("enable", true);
                dns.put("ipv6", false);
                dns.put("enhanced-mode", "fake-ip");
                dns.put("fake-ip-range", "198.18.0.1/16");
                JSONArray nameservers = new JSONArray();
                nameservers.put("https://1.1.1.1/dns-query#" + group);
                nameservers.put("https://8.8.8.8/dns-query#" + group);
                dns.put("nameserver", nameservers);
                JSONArray direct = new JSONArray();
                direct.put("8.8.8.8");
                direct.put("1.1.1.1");
                dns.put("default-nameserver", direct);
                dns.put("proxy-server-nameserver", direct);
                root.put("dns", dns);
                root.put("port", Settings.httpPort(this));
                root.put("socks-port", Settings.socksPort(this));
                root.put("mixed-port", 0);
                root.put("allow-lan", Settings.shareLan(this));
                root.put("bind-address", "*");
                output = root.toString();
            } else {
                String cleaned = stripTopLevelSection(text, "dns");
                cleaned = stripTopLevelSection(cleaned, "port");
                cleaned = stripTopLevelSection(cleaned, "socks-port");
                cleaned = stripTopLevelSection(cleaned, "mixed-port");
                cleaned = stripTopLevelSection(cleaned, "allow-lan");
                cleaned = stripTopLevelSection(cleaned, "bind-address");
                output = cleaned + "\n" + buildDnsYaml(group) + buildListenerYaml();
            }
            File backup = new File(profile.getAbsolutePath() + ".orig");
            if (!backup.exists()) {
                FileOutputStream out = new FileOutputStream(backup);
                try {
                    out.write(raw);
                } finally {
                    out.close();
                }
            }
            FileOutputStream out = new FileOutputStream(profile);
            try {
                out.write(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
            AppLog.d(TAG, "profile dns group: " + group);
        } catch (Exception e) {
            AppLog.w(TAG, "prepareProfile failed: " + e);
        }
    }

    private static byte[] readAll(File file) throws Exception {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        java.io.FileInputStream in = new java.io.FileInputStream(file);
        try {
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, n);
            }
        } finally {
            in.close();
        }
        return buffer.toByteArray();
    }

    private static String findDnsGroup(String text) {
        java.util.regex.Pattern match = java.util.regex.Pattern.compile(
                "(?i)MATCH\\s*,\\s*([^,\\s\\\"'\\]]+)");
        java.util.regex.Matcher matcher = match.matcher(text);
        String last = null;
        while (matcher.find()) {
            last = matcher.group(1).trim();
        }
        if (last != null && !last.isEmpty()
                && !"DIRECT".equalsIgnoreCase(last)
                && !"REJECT".equalsIgnoreCase(last)
                && !"REJECT-DROP".equalsIgnoreCase(last)
                && !"PASS".equalsIgnoreCase(last)) {
            return last;
        }
        return "GLOBAL";
    }

    private static String stripTopLevelSection(String text, String key) {
        StringBuilder out = new StringBuilder();
        String[] lines = text.split("\n", -1);
        boolean skipping = false;
        for (String line : lines) {
            String noCr = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            boolean topLevel = !noCr.isEmpty()
                    && !Character.isWhitespace(noCr.charAt(0))
                    && !noCr.startsWith("#");
            if (skipping) {
                if (topLevel) {
                    skipping = false;
                } else {
                    continue;
                }
            }
            if (topLevel) {
                int colon = noCr.indexOf(':');
                if (colon > 0 && noCr.substring(0, colon).trim().equals(key)) {
                    skipping = true;
                    continue;
                }
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** Local proxy listeners on the ports picked in Settings; LAN sharing opens them to the network. */
    private String buildListenerYaml() {
        return "port: " + Settings.httpPort(this) + "\n"
                + "socks-port: " + Settings.socksPort(this) + "\n"
                + "mixed-port: 0\n"
                + "allow-lan: " + (Settings.shareLan(this) ? "true" : "false") + "\n"
                + "bind-address: \"*\"\n";
    }

    private static String buildDnsYaml(String group) {
        String safe = group.replace("\\", "\\\\").replace("\"", "\\\"");
        return "dns:\n"
                + "  enable: true\n"
                + "  ipv6: false\n"
                + "  enhanced-mode: fake-ip\n"
                + "  fake-ip-range: 198.18.0.1/16\n"
                + "  default-nameserver:\n"
                + "    - 8.8.8.8\n"
                + "    - 1.1.1.1\n"
                + "  proxy-server-nameserver:\n"
                + "    - 8.8.8.8\n"
                + "    - 1.1.1.1\n"
                + "  nameserver:\n"
                + "    - \"https://1.1.1.1/dns-query#" + safe + "\"\n"
                + "    - \"https://8.8.8.8/dns-query#" + safe + "\"\n";
    }

    private boolean copyDefaultProfile(File target) {
        InputStream input = null;
        FileOutputStream out = null;
        try {
            input = getAssets().open("default_profile.yaml");
            out = new FileOutputStream(target);
            byte[] buf = new byte[8192];
            int n;
            while ((n = input.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
            return target.length() > 32;
        } catch (Exception e) {
            AppLog.w(TAG, "no bundled profile: " + e);
            return false;
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static final class Candidate {
        final String name;
        final List<String> path;

        Candidate(String name, List<String> path) {
            this.name = name;
            this.path = path;
        }
    }

    private java.util.Set<String> badNodes() {
        java.util.Set<String> result = new java.util.HashSet<String>();
        if (prefs == null) {
            return result;
        }
        long at = prefs.getLong("bad_nodes_at", 0L);
        if (at > 0L && System.currentTimeMillis() - at > 24L * 60L * 60L * 1000L) {
            prefs.edit().remove("bad_nodes").remove("bad_nodes_at").apply();
            return result;
        }
        String stored = prefs.getString("bad_nodes", "");
        if (stored != null && !stored.isEmpty()) {
            for (String part : stored.split(",")) {
                String name = part.trim();
                if (!name.isEmpty()) {
                    result.add(name);
                }
            }
        }
        return result;
    }

    private void markBadNode(String node) {
        if (node == null || node.trim().isEmpty() || prefs == null) {
            return;
        }
        node = node.trim();
        java.util.Set<String> set = badNodes();
        if (!set.add(node)) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String name : set) {
            if (sb.length() > 0) {
                sb.append(",");
            }
            sb.append(name);
        }
        prefs.edit().putString("bad_nodes", sb.toString())
                .putLong("bad_nodes_at", System.currentTimeMillis()).apply();
        AppLog.w(TAG, "marked slow/unusable node for skipping: " + node);
    }

    private java.util.Set<String> badProfiles() {
        java.util.Set<String> result = new java.util.HashSet<String>();
        if (prefs == null) {
            return result;
        }
        long at = prefs.getLong("bad_profiles_at", 0L);
        if (at > 0L && System.currentTimeMillis() - at > 24L * 60L * 60L * 1000L) {
            prefs.edit().remove("bad_profiles").remove("bad_profiles_at").apply();
            return result;
        }
        String stored = prefs.getString("bad_profiles", "");
        if (stored != null && !stored.isEmpty()) {
            for (String part : stored.split("\n")) {
                String name = part.trim();
                if (!name.isEmpty()) {
                    result.add(name);
                }
            }
        }
        return result;
    }

    private void markBadProfile(String url) {
        if (url == null || url.trim().isEmpty() || prefs == null) {
            return;
        }
        url = url.trim();
        java.util.Set<String> set = badProfiles();
        if (!set.add(url)) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String name : set) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(name);
        }
        prefs.edit().putString("bad_profiles", sb.toString())
                .putLong("bad_profiles_at", System.currentTimeMillis()).apply();
        AppLog.w(TAG, "marked profile for skipping: " + url);
    }

    /** Finds the group the MATCH rule uses, tests its nodes through the core, and selects a working one. */
    private String autoSelectNode(CoreClient core) {
        try {
            final Set<String> bad = badNodes();
            JSONObject groupsResponse = core.call("proxy.groups", new JSONObject(), 15000);
            JSONArray groupsJson = groupsResponse.optJSONArray("groups");
            if (groupsJson == null) {
                return null;
            }
            Map<String, JSONObject> groups = new HashMap<>();
            Set<String> nodeNames = new HashSet<>();
            JSONArray nodesJson = groupsResponse.optJSONArray("nodes");
            if (nodesJson != null) {
                for (int i = 0; i < nodesJson.length(); i++) {
                    JSONObject node = nodesJson.optJSONObject(i);
                    if (node != null) {
                        nodeNames.add(node.optString("name"));
                    }
                }
            }
            for (int i = 0; i < groupsJson.length(); i++) {
                JSONObject group = groupsJson.optJSONObject(i);
                if (group != null) {
                    groups.put(group.optString("name"), group);
                }
            }

            String target = findMatchGroup(core, groups);
            if (target == null) {
                for (JSONObject group : groups.values()) {
                    if ("Selector".equals(group.optString("type"))
                            && !"GLOBAL".equals(group.optString("name"))
                            && !group.optBoolean("hidden", false)) {
                        JSONArray all = group.optJSONArray("all");
                        if (all != null && all.length() > 0) {
                            target = group.optString("name");
                            break;
                        }
                    }
                }
            }
            if (target == null) {
                return null;
            }
            JSONObject targetGroup = groups.get(target);
            if (targetGroup == null) {
                return null;
            }

            List<Candidate> candidates = new ArrayList<>();
            Set<String> seenGroups = new HashSet<>();
            collectCandidates(targetGroup, groups, nodeNames, new ArrayList<String>(), candidates, seenGroups);
            if (candidates.isEmpty()) {
                JSONArray all = targetGroup.optJSONArray("all");
                if (all != null) {
                    for (int i = 0; i < all.length(); i++) {
                        String name = all.optString(i);
                        if (nodeNames.contains(name)) {
                            candidates.add(new Candidate(name, Collections.singletonList(target)));
                        }
                    }
                }
            }
            if (candidates.isEmpty()) {
                return null;
            }
            if (!bad.isEmpty()) {
                java.util.List<Candidate> filtered = new java.util.ArrayList<Candidate>();
                for (Candidate c : candidates) {
                    if (!bad.contains(c.name)) {
                        filtered.add(c);
                    }
                }
                if (!filtered.isEmpty()) {
                    candidates = filtered;
                }
            }

            // Try the node that worked last time first, if it still answers.
            String lastNode = prefs == null ? "" : prefs.getString("last_node", "");
            if (!lastNode.isEmpty() && !bad.contains(lastNode)) {
                for (int i = 0; i < candidates.size(); i++) {
                    Candidate candidate = candidates.get(i);
                    if (candidate.name.equals(lastNode)) {
                        int delay = delayTest(core, candidate.name);
                        AppLog.d(TAG, "last node " + candidate.name + " delay=" + delay);
                        if (delay > 0 && testAndSelect(core, candidate, candidates.size())) {
                            return candidate.name;
                        }
                        candidates.remove(i);
                        break;
                    }
                }
            }

            final int batchSize = 10;
            for (int start = 0; start < candidates.size(); start += batchSize) {
                if (!wantConnected) {
                    return null;
                }
                int end = Math.min(start + batchSize, candidates.size());
                updateState(STATE_CONNECTING, getString(R.string.detail_testing_node, end, candidates.size()));
                final List<Candidate> batch = candidates.subList(start, end);
                ExecutorService pool = Executors.newFixedThreadPool(batch.size());
                List<Future<Integer>> futures = new ArrayList<>();
                for (final Candidate candidate : batch) {
                    futures.add(pool.submit(new Callable<Integer>() {
                        @Override
                        public Integer call() {
                            return delayTest(core, candidate.name);
                        }
                    }));
                }
                pool.shutdown();
                // Try every node that answered pings, fastest first. A good ping
                // alone is not enough: each node must also pass the speed and
                // site check before it is selected.
                java.util.List<int[]> answered = new java.util.ArrayList<int[]>();
                for (int i = 0; i < batch.size(); i++) {
                    try {
                        int value = futures.get(i).get(12, java.util.concurrent.TimeUnit.SECONDS);
                        if (value > 0) {
                            answered.add(new int[] { i, value });
                        }
                    } catch (Exception ignored) {
                    }
                }
                Collections.sort(answered, new java.util.Comparator<int[]>() {
                    @Override
                    public int compare(int[] a, int[] b) {
                        return Integer.compare(a[1], b[1]);
                    }
                });
                for (int[] entry : answered) {
                    if (!wantConnected) {
                        return null;
                    }
                    Candidate chosen = batch.get(entry[0]);
                    AppLog.d(TAG, "delay test chose " + chosen.name + " (" + entry[1] + " ms)");
                    if (testAndSelect(core, chosen, candidates.size())) {
                        return chosen.name;
                    }
                }
            }
        } catch (Throwable t) {
            AppLog.w(TAG, "node selection failed: " + t);
        }
        return null;
    }

    private String findMatchGroup(CoreClient core, Map<String, JSONObject> groups) {
        try {
            JSONObject rulesResponse = core.call("rule.list", new JSONObject(), 15000);
            JSONArray rules = rulesResponse.optJSONArray("rules");
            if (rules == null) {
                return null;
            }
            for (int i = rules.length() - 1; i >= 0; i--) {
                JSONObject rule = rules.optJSONObject(i);
                if (rule == null) {
                    continue;
                }
                String type = rule.optString("type");
                if ("Match".equalsIgnoreCase(type) || "MATCH".equals(type)) {
                    String target = rule.optString("target");
                    if (groups.containsKey(target)) {
                        return target;
                    }
                    break;
                }
            }
        } catch (Exception e) {
            AppLog.w(TAG, "rule.list failed: " + e);
        }
        return null;
    }

    private void collectCandidates(JSONObject group, Map<String, JSONObject> groups,
            Set<String> nodeNames, List<String> path, List<Candidate> candidates, Set<String> seenGroups) {
        String groupName = group.optString("name");
        if (!seenGroups.add(groupName)) {
            return;
        }
        List<String> nextPath = new ArrayList<>(path);
        if (!groupName.isEmpty() && !"GLOBAL".equals(groupName)) {
            nextPath.add(groupName);
        }
        JSONArray all = group.optJSONArray("all");
        if (all == null) {
            return;
        }
        for (int i = 0; i < all.length(); i++) {
            String member = all.optString(i);
            if (member == null || member.isEmpty()) {
                continue;
            }
            if ("DIRECT".equals(member) || "REJECT".equals(member) || "REJECT-DROP".equals(member)
                    || "PASS".equals(member) || "COMPATIBLE".equals(member)) {
                continue;
            }
            if (nodeNames.contains(member)) {
                candidates.add(new Candidate(member, new ArrayList<>(nextPath)));
            } else if (groups.containsKey(member)) {
                collectCandidates(groups.get(member), groups, nodeNames, nextPath, candidates, seenGroups);
            }
        }
    }

    private int delayTest(CoreClient core, String proxy) {
        try {
            JSONObject params = new JSONObject();
            params.put("proxy", proxy);
            params.put("url", "https://www.gstatic.com/generate_204");
            params.put("timeout", 4000);
            params.put("expected", "200-399");
            JSONObject result = core.call("delay.test", params, 10000);
            return result.optInt("value", -1);
        } catch (Exception e) {
            return -1;
        }
    }

    private boolean testAndSelect(CoreClient core, Candidate candidate, int total) {
        try {
            if (candidate.path.isEmpty()) {
                return false;
            }
            for (int i = 0; i < candidate.path.size() - 1; i++) {
                selectProxy(core, candidate.path.get(i), candidate.path.get(i + 1));
            }
            String parent = candidate.path.get(candidate.path.size() - 1);
            selectProxy(core, parent, candidate.name);
            sleepQuietly(300);
            if (!wantConnected) {
                return false;
            }
            // A good ping is not enough: the node must download real data and
            // open YouTube and Facebook, otherwise it is skipped.
            NodeCheck.Result check = NodeCheck.test(Settings.httpPort(this));
            if (!wantConnected) {
                return false;
            }
            if (!check.usable()) {
                AppLog.w(TAG, "node " + candidate.name + " is not usable: "
                        + check.describe() + "; skipping it");
                markBadNode(candidate.name);
                return false;
            }
            AppLog.d(TAG, "node " + candidate.name + " is usable: " + check.describe());
            if (prefs != null) {
                prefs.edit().putString("last_node", candidate.name).apply();
            }
            return true;
        } catch (Exception e) {
            AppLog.w(TAG, "select failed for " + candidate.name + ": " + e);
        }
        return false;
    }

    private void selectProxy(CoreClient core, String group, String proxy) throws Exception {
        JSONObject params = new JSONObject();
        params.put("group", group);
        params.put("proxy", proxy);
        core.call("proxy.select", params, 10000);
    }

    private void sendNetworkUpdate(CoreClient core, boolean changed) {
        try {
            JSONObject params = new JSONObject();
            params.put("interfaceChanged", changed);
            List<String> dns = currentDnsServers();
            if (!dns.isEmpty()) {
                params.put("dnsServers", new JSONArray(dns));
            }
            core.call("network.update", params, 10000);
        } catch (Exception e) {
            AppLog.w(TAG, "network.update failed: " + e);
        }
    }

    private List<String> currentDnsServers() {
        List<String> result = new ArrayList<>();
        try {
            if (connectivity == null) {
                return result;
            }
            Network active = connectivity.getActiveNetwork();
            if (active == null) {
                return result;
            }
            LinkProperties link = connectivity.getLinkProperties(active);
            if (link == null) {
                return result;
            }
            for (InetAddress address : link.getDnsServers()) {
                String host = address.getHostAddress();
                if (host == null) {
                    continue;
                }
                if (address instanceof java.net.Inet6Address) {
                    host = "[" + host + "]";
                }
                String text = host + ":53";
                if (!result.contains(text)) {
                    result.add(text);
                }
            }
        } catch (Exception e) {
            AppLog.w(TAG, "dns lookup failed: " + e);
        }
        return result;
    }

    private void registerNetworkCallback() {
        if (networkCallback != null || connectivity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                final CoreClient active = client;
                if (active == null || !wantConnected) {
                    return;
                }
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        if (wantConnected && client == active) {
                            sendNetworkUpdate(active, true);
                        }
                    }
                });
            }

            @Override
            public void onLost(Network network) {
                if (connectedNow && wantConnected && prefs.getBoolean("wanted", false)
                        && Settings.autoReconnect(YaldaVpnService.this)) {
                    AppLog.d(TAG, "network lost; will reconnect if needed");
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                            new Runnable() {
                                @Override
                                public void run() {
                                    if (connectedNow && wantConnected
                                            && prefs.getBoolean("wanted", false)
                                            && Settings.autoReconnect(YaldaVpnService.this)
                                            && !probeTunnel()) {
                                        scheduleReconnect("network lost");
                                    }
                                }
                            }, 3000);
                }
            }
        };
        try {
            connectivity.registerDefaultNetworkCallback(networkCallback);
        } catch (Exception e) {
            AppLog.w(TAG, "network callback failed: " + e);
            networkCallback = null;
        }
    }

    private void unregisterNetworkCallback() {
        if (networkCallback != null && connectivity != null) {
            try {
                connectivity.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
        }
        networkCallback = null;
    }

    private void cleanup() {
        cleanup(true);
    }

    private void cleanup(boolean announce) {
        connectedNow = false;
        healthFailures = 0;
        unregisterNetworkCallback();
        CoreClient active;
        synchronized (lock) {
            active = client;
            client = null;
            if (tunActive && active != null) {
                try {
                    active.call("tun.stop", new JSONObject(), 10000);
                } catch (Exception e) {
                    AppLog.w(TAG, "tun.stop failed: " + e);
                }
            }
            tunActive = false;
        }
        try {
            Mobile.setPlatformHost(null);
        } catch (Throwable ignored) {
        }
        if (active != null) {
            active.close();
        }
        if (announce && prefs != null && !STATE_ERROR.equals(prefs.getString(EXTRA_STATE, ""))) {
            updateState(STATE_DISCONNECTED, getString(R.string.detail_disconnected));
        }
    }

    private void finishService() {
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
        }
    }

    private String describe(Throwable t) {
        String message = t.getMessage();
        if (message == null || message.isEmpty()) {
            message = t.getClass().getSimpleName();
        }
        return message;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) {
                return;
            }
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW);
                channel.setDescription(getString(R.string.notification_channel));
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | pendingIntentFlags());
        Intent stop = new Intent(this, YaldaVpnService.class);
        stop.setAction(ACTION_DISCONNECT);
        PendingIntent stopPending = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | pendingIntentFlags());
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .setContentIntent(pending)
                .addAction(0, getString(R.string.disconnect), stopPending);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            builder.setVisibility(Notification.VISIBILITY_PUBLIC);
        }
        return builder.build();
    }

    private int pendingIntentFlags() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_IMMUTABLE
                : 0;
    }

    private void startForegroundCompat(String text) {
        startForeground(NOTIFICATION_ID, buildNotification(text));
    }

    private void updateNotification(String text) {
        try {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, buildNotification(text));
            }
        } catch (Exception ignored) {
        }
    }

    private void updateState(String state, String detail) {
        updateState(state, detail, null, null);
    }

    private void updateState(String state, String detail, Boolean yt, Boolean fb) {
        if (prefs != null) {
            SharedPreferences.Editor editor = prefs.edit();
            editor.putString(EXTRA_STATE, state);
            editor.putString(EXTRA_DETAIL, detail);
            if (yt != null) {
                editor.putBoolean("yt", yt);
            }
            if (fb != null) {
                editor.putBoolean("fb", fb);
            }
            editor.apply();
        }
        Intent intent = new Intent(BROADCAST_STATE);
        intent.setPackage(getPackageName());
        intent.putExtra(EXTRA_STATE, state);
        intent.putExtra(EXTRA_DETAIL, detail);
        if (yt != null && fb != null) {
            intent.putExtra(EXTRA_YT, yt);
            intent.putExtra(EXTRA_FB, fb);
        }
        sendBroadcast(intent);
    }

    @Override
    public void onRevoke() {
        wantConnected = false;
        prefs.edit().putBoolean("wanted", false).apply();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                cleanup();
                finishService();
            }
        });
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        running = false;
        wantConnected = false;
        if (watchdog != null) {
            watchdog.shutdownNow();
            watchdog = null;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                cleanup();
            }
        });
        executor.shutdown();
        super.onDestroy();
    }

    private final class Host implements PlatformHost {
        @Override
        public boolean protect(int fd) {
            try {
                return YaldaVpnService.this.protect(fd);
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public int resolveUid(int protocol, String source, String target) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || connectivity == null) {
                return -1;
            }
            try {
                InetSocketAddress src = parseAddress(source);
                InetSocketAddress dst = parseAddress(target);
                if (src == null || dst == null) {
                    return -1;
                }
                return connectivity.getConnectionOwnerUid(protocol, src, dst);
            } catch (Throwable t) {
                return -1;
            }
        }

        @Override
        public String resolvePackage(int uid) {
            String cached = packageCache.get(uid);
            if (cached != null) {
                return cached;
            }
            String name = "";
            try {
                String[] packages = getPackageManager().getPackagesForUid(uid);
                if (packages != null && packages.length > 0) {
                    name = packages[0];
                }
            } catch (Throwable ignored) {
            }
            packageCache.put(uid, name);
            return name;
        }

        private InetSocketAddress parseAddress(String text) {
            if (text == null) {
                return null;
            }
            try {
                String host;
                int port;
                if (text.startsWith("[")) {
                    int close = text.indexOf("]:");
                    if (close < 0) {
                        return null;
                    }
                    host = text.substring(1, close);
                    port = Integer.parseInt(text.substring(close + 2));
                } else {
                    int colon = text.lastIndexOf(':');
                    if (colon < 0) {
                        return null;
                    }
                    host = text.substring(0, colon);
                    port = Integer.parseInt(text.substring(colon + 1));
                }
                return new InetSocketAddress(InetAddress.getByName(host), port);
            } catch (Throwable t) {
                return null;
            }
        }
    }
}
