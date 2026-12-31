package com.yalda.vpn;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;

public class MainActivity extends Activity {
    private static final int REQUEST_VPN = 100;

    private SharedPreferences prefs;
    private SplitFlapView connectButton;
    private View skipNodeButton;
    private View skipProfileButton;
    private TextView statusText;
    private TextView detailText;
    private TextView profileInfo;
    private View statusDot;
    private View updateCard;
    private TextView updateText;
    private TextView updateButton;
    private android.widget.ProgressBar updateProgress;
    private TextView versionText;
    private Updater.Release update;
    private boolean batteryAsked = false;

    private String state = YaldaVpnService.STATE_DISCONNECTED;
    private String appliedLang = "en";
    private boolean receiverRegistered = false;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !YaldaVpnService.BROADCAST_STATE.equals(intent.getAction())) {
                return;
            }
            String next = intent.getStringExtra(YaldaVpnService.EXTRA_STATE);
            String detail = intent.getStringExtra(YaldaVpnService.EXTRA_DETAIL);
            applyState(next == null ? YaldaVpnService.STATE_DISCONNECTED : next, detail);
        }
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences("yalda_state", MODE_PRIVATE);
        appliedLang = Lang.current(this);

        connectButton = findViewById(R.id.connectButton);
        skipNodeButton = findViewById(R.id.skipNodeButton);
        skipProfileButton = findViewById(R.id.skipProfileButton);
        statusText = findViewById(R.id.statusText);
        detailText = findViewById(R.id.detailText);
        profileInfo = null;
        statusDot = findViewById(R.id.statusDot);
        updateCard = findViewById(R.id.updateCard);
        updateText = findViewById(R.id.updateText);
        updateButton = findViewById(R.id.updateButton);
        updateProgress = findViewById(R.id.updateProgress);
        versionText = findViewById(R.id.versionText);
        if (versionText != null) {
            versionText.setText("v" + BuildConfig.VERSION_NAME);
        }
        updateButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onUpdateClicked();
            }
        });

        connectButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onConnectClicked();
            }
        });
        if (skipNodeButton != null) {
            skipNodeButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    skipNode();
                }
            });
        }
        if (skipProfileButton != null) {
            skipProfileButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    skipProfile();
                }
            });
        }
        findViewById(R.id.settingsButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        findViewById(R.id.donateButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DonateActivity.class));
            }
        });
        refreshProfileInfo();
        ProfileUpdater.schedule(this);
        showUpdate(Updater.known());
        Updater.checkOnce(this, new Updater.Listener() {
            @Override
            public void onResult(Updater.Release release) {
                showUpdate(release);
            }
        });
    }

    private void showUpdate(final Updater.Release release) {
        update = release;
        if (release == null) {
            updateCard.setVisibility(View.GONE);
            return;
        }
        updateText.setText(getString(R.string.update_available, release.version));
        updateButton.setText(Updater.isDownloaded(this, release)
                ? R.string.update_install
                : R.string.update_download);
        updateCard.setVisibility(View.VISIBLE);
    }

    private void onUpdateClicked() {
        final Updater.Release release = update;
        if (release == null) {
            return;
        }
        if (Updater.isDownloaded(this, release)) {
            installUpdate();
            return;
        }
        updateButton.setEnabled(false);
        updateButton.setText(R.string.update_downloading);
        if (updateProgress != null) {
            updateProgress.setVisibility(View.VISIBLE);
            updateProgress.setIndeterminate(true);
            updateProgress.setProgress(0);
        }
        Updater.download(this, release, new Updater.Progress() {
            @Override
            public void onProgress(int percent) {
                if (updateProgress == null) {
                    return;
                }
                if (percent < 0) {
                    updateProgress.setIndeterminate(true);
                } else {
                    updateProgress.setIndeterminate(false);
                    updateProgress.setProgress(percent);
                }
            }

            @Override
            public void onDone(boolean ok, File file) {
                updateButton.setEnabled(true);
                if (updateProgress != null) {
                    updateProgress.setVisibility(View.GONE);
                }
                if (ok) {
                    showUpdate(release);
                    installUpdate();
                } else {
                    updateButton.setText(R.string.update_download);
                    Toast.makeText(MainActivity.this, R.string.update_failed,
                            Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void installUpdate() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            if (!getPackageManager().canRequestPackageInstalls()) {
                Intent intent = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                intent.setData(android.net.Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                Toast.makeText(this, R.string.update_install_permission, Toast.LENGTH_LONG).show();
                return;
            }
        }
        try {
            Updater.install(this, new File(getCacheDir(), "YaldaVPN-update.apk"));
        } catch (Exception e) {
            Toast.makeText(this, R.string.update_failed, Toast.LENGTH_LONG).show();
        }
    }

    /** Android can stop the VPN to save power; send the user to the system screen once. */
    private boolean askBatteryExemption() {
        if (Battery.isExempt(this)) {
            return true;
        }
        if (batteryAsked) {
            return true;
        }
        batteryAsked = true;
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.battery_dialog_title)
                .setMessage(R.string.battery_dialog_message)
                .setPositiveButton(R.string.battery_action, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        Battery.openSettings(MainActivity.this);
                    }
                })
                .setNegativeButton(R.string.battery_later, null)
                .show();
        return false;
    }

    private ArrayList<String> buildUrlList() {
        return Settings.enabledProfileUrls(this);
    }

    private void onConnectClicked() {
        if (!YaldaVpnService.STATE_CONNECTED.equals(state)
                && !YaldaVpnService.STATE_CONNECTING.equals(state)
                && !askBatteryExemption()) {
            return;
        }
        if (YaldaVpnService.STATE_CONNECTED.equals(state)
                || YaldaVpnService.STATE_CONNECTING.equals(state)) {
            sendServiceAction(YaldaVpnService.ACTION_DISCONNECT);
            applyState(YaldaVpnService.STATE_DISCONNECTED, getString(R.string.detail_disconnecting));
            return;
        }
        if (buildUrlList().isEmpty()) {
            Toast.makeText(this, R.string.urls_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        if (Settings.isProxyMode(this)) {
            startVpnService();
            return;
        }
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQUEST_VPN);
        } else {
            startVpnService();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_VPN) {
            if (resultCode == RESULT_OK) {
                startVpnService();
            } else {
                applyState(YaldaVpnService.STATE_DISCONNECTED, getString(R.string.detail_permission_denied));
            }
        }
    }

    private void startVpnService() {
        Intent intent = new Intent(this, YaldaVpnService.class);
        intent.setAction(YaldaVpnService.ACTION_CONNECT);
        ArrayList<String> urls = buildUrlList();
        if (!urls.isEmpty()) {
            intent.putExtra(YaldaVpnService.EXTRA_URL, urls.get(0));
        }
        intent.putStringArrayListExtra(YaldaVpnService.EXTRA_URLS, urls);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        applyState(YaldaVpnService.STATE_CONNECTING, getString(R.string.detail_preparing));
    }

    private void sendServiceAction(String action) {
        Intent intent = new Intent(this, YaldaVpnService.class);
        intent.setAction(action);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    private void skipNode() {
        if (!YaldaVpnService.isRunning()) {
            return;
        }
        sendServiceAction(YaldaVpnService.ACTION_SKIP_NODE);
        applyState(YaldaVpnService.STATE_CONNECTING, getString(R.string.detail_finding_node));
    }

    private void skipProfile() {
        if (!YaldaVpnService.isRunning()) {
            return;
        }
        sendServiceAction(YaldaVpnService.ACTION_SKIP_PROFILE);
        applyState(YaldaVpnService.STATE_CONNECTING, getString(R.string.detail_downloading));
    }

    private void refreshProfileInfo() {
        // Profile status is no longer shown on the home screen.
    }

    private void applyState(String next, String detail) {
        state = next == null ? YaldaVpnService.STATE_DISCONNECTED : next;
        String shownDetail = detail;
        if (shownDetail == null || shownDetail.isEmpty()) {
            shownDetail = getString(R.string.detail_disconnected);
        }
        detailText.setText(shownDetail);
        if (skipNodeButton != null) {
            skipNodeButton.setVisibility(View.GONE);
        }
        if (skipProfileButton != null) {
            skipProfileButton.setVisibility(View.GONE);
        }
        if (YaldaVpnService.STATE_CONNECTED.equals(state)) {
            statusText.setText(R.string.status_connected);
            statusDot.setBackgroundResource(R.drawable.dot_on);
            setToggle("DISCONNECT", getString(R.string.disconnect));
            if (skipNodeButton != null) {
                skipNodeButton.setVisibility(View.VISIBLE);
            }
            if (skipProfileButton != null) {
                skipProfileButton.setVisibility(View.VISIBLE);
            }
        } else if (YaldaVpnService.STATE_CONNECTING.equals(state)) {
            statusText.setText(R.string.status_connecting);
            statusDot.setBackgroundResource(R.drawable.dot_connecting);
            setToggle("CONNECTING", getString(R.string.cancel));
        } else if (YaldaVpnService.STATE_ERROR.equals(state)) {
            statusText.setText(R.string.status_error);
            statusDot.setBackgroundResource(R.drawable.dot_error);
            setToggle("CONNECT", getString(R.string.connect));
            Toast.makeText(this, shownDetail, Toast.LENGTH_LONG).show();
        } else {
            statusText.setText(R.string.status_disconnected);
            statusDot.setBackgroundResource(R.drawable.dot_off);
            setToggle("CONNECT", getString(R.string.connect));
        }
    }

    private void setToggle(String word, String spoken) {
        connectButton.setLabel(word);
        connectButton.setContentDescription(spoken);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Lang.current(this).equals(appliedLang)) {
            recreate();
            return;
        }
        Updater.checkOnce(this, new Updater.Listener() {
            @Override
            public void onResult(Updater.Release release) {
                showUpdate(release);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter(YaldaVpnService.BROADCAST_STATE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(stateReceiver, filter);
            }
            receiverRegistered = true;
        }
        refreshProfileInfo();
        loadSavedState();
    }

    private void loadSavedState() {
        String savedState = prefs.getString(YaldaVpnService.EXTRA_STATE, YaldaVpnService.STATE_DISCONNECTED);
        String savedDetail = prefs.getString(YaldaVpnService.EXTRA_DETAIL, "");
        if (!YaldaVpnService.isRunning()
                && !YaldaVpnService.STATE_DISCONNECTED.equals(savedState)) {
            savedState = YaldaVpnService.STATE_DISCONNECTED;
            savedDetail = getString(R.string.detail_disconnected);
            prefs.edit().putString(YaldaVpnService.EXTRA_STATE, savedState)
                    .putString(YaldaVpnService.EXTRA_DETAIL, savedDetail).apply();
        }
        // Default details are re-read in the current language after a language change.
        if (YaldaVpnService.STATE_DISCONNECTED.equals(savedState)) {
            savedDetail = getString(R.string.detail_disconnected);
        } else if (YaldaVpnService.STATE_CONNECTED.equals(savedState)) {
            String ip = prefs.getString("last_ip", "");
            String country = prefs.getString("last_country", "");
            if (ip == null || ip.isEmpty()) {
                savedDetail = getString(R.string.detail_connected);
            } else if (country == null || country.isEmpty()) {
                savedDetail = getString(R.string.detail_connected_ip, ip);
            } else {
                savedDetail = getString(R.string.detail_connected_ip_country, ip, country);
            }
        } else if (YaldaVpnService.STATE_ERROR.equals(savedState)) {
            savedDetail = getString(R.string.error_connect);
        }
        applyState(savedState, savedDetail);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (receiverRegistered) {
            unregisterReceiver(stateReceiver);
            receiverRegistered = false;
        }
    }
}
