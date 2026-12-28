package com.yalda.vpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Language, connection mode, split tunneling, LAN sharing, ports and profile URLs. */
public class SettingsActivity extends Activity {
    private static final int REQUEST_PICK_PROFILE = 4201;

    private LinearLayout root;
    private LinearLayout urlList;
    private EditText urlInput;
    private TextView splitCount;
    private TextView lanAddress;
    private TextView socksValue;
    private TextView httpValue;
    private TextView batteryState;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundResource(R.drawable.bg_screen);
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bg.setImageResource(R.drawable.bg_space);
        frame.addView(bg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int pad = dp(20);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(18), pad, dp(28));
        scroll.addView(root);
        frame.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);

        root.addView(buildHeader(getString(R.string.settings_title)));
        root.addView(buildLanguageCard());
        root.addView(buildModeCard());
        root.addView(buildReconnectCard());
        root.addView(buildKillSwitchCard());
        root.addView(buildSoundCard());
        root.addView(buildBatteryCard());
        root.addView(buildSplitCard());
        root.addView(buildShareCard());
        root.addView(buildPortsCard());
        root.addView(buildUrlsCard());
        root.addView(buildLogsCard());
        root.addView(buildAboutCard());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshSplitCount();
        refreshLanAddress();
        refreshBatteryState();
    }

    private View buildHeader(String title) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("\u2190");
        back.setTextSize(24f);
        back.setTextColor(getColor(R.color.text_primary));
        back.setGravity(Gravity.CENTER);
        back.setContentDescription(getString(R.string.back));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        row.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView label = new TextView(this);
        label.setText(title);
        label.setTextSize(22f);
        label.setTextColor(getColor(R.color.text_primary));
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        label.setPadding(dp(8), 0, 0, 0);
        row.addView(label);
        return row;
    }

    private LinearLayout card(String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        card.setLayoutParams(lp);
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(14f);
        heading.setTextColor(getColor(R.color.accent));
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        heading.setPadding(0, 0, 0, dp(6));
        card.addView(heading);
        return card;
    }

    private TextView body(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(13f);
        view.setLineSpacing(dp(3), 1f);
        view.setTextColor(getColor(R.color.text_muted));
        view.setPadding(0, dp(4), 0, dp(4));
        return view;
    }

    private RadioButton radio(String text, int id) {
        RadioButton button = new RadioButton(this);
        button.setId(id);
        button.setText(text);
        button.setTextSize(15f);
        button.setTextColor(getColor(R.color.text_primary));
        button.setPadding(dp(4), dp(6), dp(4), dp(6));
        return button;
    }

    private View buildLanguageCard() {
        LinearLayout card = card(getString(R.string.language));
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        final int baseId = 1001;
        for (int i = 0; i < Lang.CODES.length; i++) {
            group.addView(radio(Lang.LABELS[i], baseId + i));
        }
        group.check(baseId + Lang.indexOf(Lang.current(this)));
        group.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup parent, int checkedId) {
                int index = checkedId - baseId;
                if (index >= 0 && index < Lang.CODES.length) {
                    Lang.apply(SettingsActivity.this, Lang.CODES[index]);
                }
            }
        });
        card.addView(group);
        card.addView(body(getString(R.string.language_hint)));
        return card;
    }

    private View buildModeCard() {
        LinearLayout card = card(getString(R.string.mode_title));
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        final int VPN_ID = 2001;
        final int PROXY_ID = 2002;
        group.addView(radio(getString(R.string.mode_vpn), VPN_ID));
        group.addView(radio(getString(R.string.mode_proxy), PROXY_ID));
        group.check(Settings.isProxyMode(this) ? PROXY_ID : VPN_ID);
        group.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup parent, int checkedId) {
                Settings.setProxyMode(SettingsActivity.this, checkedId == PROXY_ID);
            }
        });
        card.addView(group);
        card.addView(body(getString(R.string.mode_hint)));
        card.addView(body(getString(R.string.next_connect)));
        return card;
    }

    private Switch switchRow(String text, boolean checked, final java.util.function.Consumer<Boolean> onChange) {
        Switch toggle = new Switch(this);
        toggle.setText(text);
        toggle.setTextSize(15f);
        toggle.setTextColor(getColor(R.color.text_primary));
        toggle.setChecked(checked);
        toggle.setPadding(0, dp(6), 0, dp(6));
        toggle.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                onChange.accept(isChecked);
            }
        });
        return toggle;
    }

    private View buildReconnectCard() {
        LinearLayout card = card(getString(R.string.auto_reconnect));
        card.addView(switchRow(getString(R.string.auto_reconnect), Settings.autoReconnect(this),
                new java.util.function.Consumer<Boolean>() {
                    @Override
                    public void accept(Boolean value) {
                        Settings.setAutoReconnect(SettingsActivity.this, value);
                    }
                }));
        card.addView(body(getString(R.string.auto_reconnect_hint)));
        return card;
    }

    private View buildKillSwitchCard() {
        LinearLayout card = card(getString(R.string.kill_switch));
        card.addView(switchRow(getString(R.string.kill_switch), Settings.killSwitch(this),
                new java.util.function.Consumer<Boolean>() {
                    @Override
                    public void accept(Boolean value) {
                        Settings.setKillSwitch(SettingsActivity.this, value);
                    }
                }));
        card.addView(body(getString(R.string.kill_switch_hint)));
        return card;
    }

    private View buildSoundCard() {
        LinearLayout card = card(getString(R.string.mute_connect_sound));
        card.addView(switchRow(getString(R.string.mute_connect_sound), Settings.muteConnectSound(this),
                new java.util.function.Consumer<Boolean>() {
                    @Override
                    public void accept(Boolean value) {
                        Settings.setMuteConnectSound(SettingsActivity.this, value);
                    }
                }));
        card.addView(body(getString(R.string.mute_connect_sound_hint)));
        return card;
    }

    private View buildBatteryCard() {
        LinearLayout card = card(getString(R.string.battery_title));
        batteryState = body("");
        batteryState.setTextColor(getColor(R.color.accent));
        card.addView(batteryState);
        Button open = new Button(this);
        open.setText(R.string.battery_action);
        open.setTextColor(getColor(R.color.text_primary));
        open.setTextSize(14f);
        open.setAllCaps(false);
        open.setBackgroundResource(R.drawable.btn_secondary);
        open.setStateListAnimator(null);
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Battery.openSettings(SettingsActivity.this);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        lp.topMargin = dp(8);
        card.addView(open, lp);
        card.addView(body(getString(R.string.battery_hint)));
        refreshBatteryState();
        return card;
    }

    private void refreshBatteryState() {
        if (batteryState == null) {
            return;
        }
        boolean exempt = Battery.isExempt(this);
        batteryState.setText(exempt ? R.string.battery_ok : R.string.battery_need);
        batteryState.setTextColor(getColor(exempt ? R.color.accent : R.color.danger));
    }

    private View buildSplitCard() {
        LinearLayout card = card(getString(R.string.split_title));
        card.addView(switchRow(getString(R.string.split_enable), Settings.splitEnabled(this),
                new java.util.function.Consumer<Boolean>() {
                    @Override
                    public void accept(Boolean value) {
                        Settings.setSplitEnabled(SettingsActivity.this, value);
                    }
                }));
        splitCount = body("");
        card.addView(splitCount);
        Button choose = new Button(this);
        choose.setText(R.string.split_choose);
        choose.setTextColor(getColor(R.color.text_primary));
        choose.setTextSize(14f);
        choose.setAllCaps(false);
        choose.setBackgroundResource(R.drawable.btn_secondary);
        choose.setStateListAnimator(null);
        choose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, SplitTunnelActivity.class));
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        lp.topMargin = dp(8);
        card.addView(choose, lp);
        card.addView(body(getString(R.string.split_hint)));
        card.addView(body(getString(R.string.next_connect)));
        return card;
    }

    private void refreshSplitCount() {
        if (splitCount == null) {
            return;
        }
        int count = Settings.splitApps(this).size();
        splitCount.setText(count == 0
                ? getString(R.string.split_none)
                : getString(R.string.split_count, count));
    }

    private View buildShareCard() {
        LinearLayout card = card(getString(R.string.share_lan));
        card.addView(switchRow(getString(R.string.share_lan), Settings.shareLan(this),
                new java.util.function.Consumer<Boolean>() {
                    @Override
                    public void accept(Boolean value) {
                        Settings.setShareLan(SettingsActivity.this, value);
                        refreshLanAddress();
                    }
                }));
        lanAddress = new TextView(this);
        lanAddress.setTextSize(13f);
        lanAddress.setTextColor(getColor(R.color.accent));
        lanAddress.setPadding(0, dp(4), 0, dp(4));
        card.addView(lanAddress);
        card.addView(body(getString(R.string.share_lan_hint)));
        card.addView(body(getString(R.string.next_connect)));
        return card;
    }

    private void refreshLanAddress() {
        if (lanAddress == null) {
            return;
        }
        if (!Settings.shareLan(this)) {
            lanAddress.setVisibility(View.GONE);
            return;
        }
        String ip = Settings.lanAddress(this);
        if (ip == null) {
            lanAddress.setText(R.string.next_connect);
        } else {
            String text = getString(R.string.share_lan_address, ip)
                    + "\nSOCKS5 " + ip + ":" + Settings.socksPort(this)
                    + "  ·  HTTP " + ip + ":" + Settings.httpPort(this);
            lanAddress.setText(text);
        }
        lanAddress.setVisibility(View.VISIBLE);
    }

    private View buildPortsCard() {
        LinearLayout card = card(getString(R.string.ports_title));
        socksValue = portRow(card, getString(R.string.socks_port), true);
        httpValue = portRow(card, getString(R.string.http_port), false);
        card.addView(body(getString(R.string.ports_hint)));
        renderPorts();
        return card;
    }

    private TextView portRow(LinearLayout card, String label, final boolean socks) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView title = new TextView(this);
        title.setText(label);
        title.setTextSize(15f);
        title.setTextColor(getColor(R.color.text_primary));
        row.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView value = new TextView(this);
        value.setTextSize(16f);
        value.setTextColor(getColor(R.color.accent));
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(value);
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptPort(socks);
            }
        });
        card.addView(row);
        return value;
    }

    private void renderPorts() {
        if (socksValue != null) {
            socksValue.setText(String.valueOf(Settings.socksPort(this)));
        }
        if (httpValue != null) {
            httpValue.setText(String.valueOf(Settings.httpPort(this)));
        }
    }

    private void promptPort(final boolean socks) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint(R.string.port_prompt);
        input.setText(String.valueOf(socks ? Settings.socksPort(this) : Settings.httpPort(this)));
        input.setTextColor(getColor(R.color.text_primary));
        input.setHintTextColor(getColor(R.color.text_muted));
        new AlertDialog.Builder(this)
                .setTitle(socks ? R.string.socks_port : R.string.http_port)
                .setView(input)
                .setPositiveButton(R.string.port_save, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int value;
                        try {
                            value = Integer.parseInt(input.getText().toString().trim());
                        } catch (Exception e) {
                            Toast.makeText(SettingsActivity.this, R.string.port_invalid,
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        int other = socks ? Settings.httpPort(SettingsActivity.this)
                                : Settings.socksPort(SettingsActivity.this);
                        if (value < Settings.MIN_PORT || value > Settings.MAX_PORT || value == other) {
                            Toast.makeText(SettingsActivity.this, R.string.port_invalid,
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (socks) {
                            Settings.setPorts(SettingsActivity.this, value, other);
                        } else {
                            Settings.setPorts(SettingsActivity.this, other, value);
                        }
                        renderPorts();
                        refreshLanAddress();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private View buildUrlsCard() {
        LinearLayout card = card(getString(R.string.urls_title));
        card.addView(body(getString(R.string.urls_hint)));
        urlList = new LinearLayout(this);
        urlList.setOrientation(LinearLayout.VERTICAL);
        card.addView(urlList);
        LinearLayout addRow = new LinearLayout(this);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams addRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        addRowLp.topMargin = dp(10);
        urlInput = new EditText(this);
        urlInput.setHint(R.string.url_hint);
        urlInput.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setTextColor(getColor(R.color.text_primary));
        urlInput.setHintTextColor(getColor(R.color.text_muted));
        urlInput.setTextSize(13f);
        urlInput.setBackgroundResource(R.drawable.bg_input);
        urlInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        addRow.addView(urlInput, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button add = new Button(this);
        add.setText(R.string.add_url);
        add.setTextColor(getColor(R.color.text_primary));
        add.setTextSize(14f);
        add.setAllCaps(false);
        add.setBackgroundResource(R.drawable.btn_secondary);
        add.setStateListAnimator(null);
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(dp(90), dp(46));
        addLp.leftMargin = dp(8);
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addUrl();
            }
        });
        addRow.addView(add, addLp);
        card.addView(addRow, addRowLp);
        Button addFile = new Button(this);
        addFile.setText(R.string.add_file);
        addFile.setTextColor(getColor(R.color.text_primary));
        addFile.setTextSize(14f);
        addFile.setAllCaps(false);
        addFile.setBackgroundResource(R.drawable.btn_secondary);
        addFile.setStateListAnimator(null);
        addFile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickProfileFile();
            }
        });
        LinearLayout.LayoutParams fileLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        fileLp.topMargin = dp(8);
        card.addView(addFile, fileLp);
        Button resetUrls = new Button(this);
        resetUrls.setText(R.string.reset_default);
        resetUrls.setTextColor(getColor(R.color.text_primary));
        resetUrls.setTextSize(14f);
        resetUrls.setAllCaps(false);
        resetUrls.setBackgroundResource(R.drawable.btn_secondary);
        resetUrls.setStateListAnimator(null);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        resetLp.topMargin = dp(8);
        resetUrls.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Settings.resetProfileUrls(SettingsActivity.this);
                refreshUrls();
            }
        });
        card.addView(resetUrls, resetLp);
        refreshUrls();
        return card;
    }

    /** Opens the system file picker for a local YAML or JSON profile. */
    private void pickProfileFile() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                    "application/yaml", "application/x-yaml", "text/yaml", "text/x-yaml",
                    "application/json", "text/plain", "application/octet-stream"
            });
            startActivityForResult(intent, REQUEST_PICK_PROFILE);
        } catch (Exception e) {
            Toast.makeText(this, R.string.file_pick_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_PROFILE || resultCode != RESULT_OK || data == null) {
            return;
        }
        final Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final File saved = saveLocalProfile(uri);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            List<String> urls = new ArrayList<String>(Settings.profileUrls(SettingsActivity.this));
                            String source = "file://" + saved.getAbsolutePath();
                            if (!urls.contains(source)) {
                                urls.add(source);
                                Settings.saveProfileUrls(SettingsActivity.this, urls);
                            }
                            refreshUrls();
                            Toast.makeText(SettingsActivity.this,
                                    getString(R.string.file_added, saved.getName()),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Exception e) {
                    AppLog.w("YaldaVpn", "local profile import failed: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(SettingsActivity.this, R.string.file_invalid,
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }, "yalda-profile-file").start();
    }

    /** Copies the picked file into app storage and checks that it is a Clash profile. */
    private File saveLocalProfile(Uri uri) throws Exception {
        if (uri.getScheme() != null && "file".equals(uri.getScheme()) && uri.getPath() != null) {
            File direct = new File(uri.getPath());
            if (direct.isFile()) {
                return direct;
            }
        }
        java.io.InputStream input = getContentResolver().openInputStream(uri);
        if (input == null) {
            throw new IllegalStateException("Cannot open file");
        }
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try {
            byte[] chunk = new byte[8192];
            int n;
            int total = 0;
            while ((n = input.read(chunk)) != -1) {
                total += n;
                if (total > 6 * 1024 * 1024) {
                    throw new IllegalStateException("Profile is too large");
                }
                buffer.write(chunk, 0, n);
            }
        } finally {
            input.close();
        }
        byte[] bytes = buffer.toByteArray();
        String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        String lower = text.toLowerCase();
        if (bytes.length < 32) {
            throw new IllegalStateException("Profile is empty");
        }
        if (lower.contains("<html") || lower.contains("<!doctype html")) {
            throw new IllegalStateException("Not a profile");
        }
        if (!text.contains("proxies") && !text.contains("proxy-providers")) {
            throw new IllegalStateException("Not a Clash profile");
        }
        File dir = new File(getFilesDir(), "local_profiles");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        File target = new File(dir, "profile-" + System.currentTimeMillis() + ".yaml");
        java.io.FileOutputStream out = new java.io.FileOutputStream(target);
        try {
            out.write(bytes);
            out.flush();
        } finally {
            out.close();
        }
        return target;
    }

    private void refreshUrls() {
        urlList.removeAllViews();
        List<String> urls = Settings.profileUrls(this);
        if (urls.isEmpty()) {
            urlList.addView(body(getString(R.string.urls_empty)));
            return;
        }
        for (int i = 0; i < urls.size(); i++) {
            final String url = urls.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            CheckBox checkBox = new CheckBox(this);
            checkBox.setChecked(Settings.isProfileUrlEnabled(this, url));
            checkBox.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                    Settings.setProfileUrlEnabled(SettingsActivity.this, url, isChecked);
                }
            });
            row.addView(checkBox, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            TextView text = new TextView(this);
            text.setText(url);
            text.setTextSize(12f);
            text.setTextColor(getColor(R.color.text_primary));
            row.addView(text, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView remove = new TextView(this);
            remove.setText(R.string.remove);
            remove.setTextSize(13f);
            remove.setTextColor(getColor(R.color.danger));
            remove.setPadding(dp(10), dp(6), dp(4), dp(6));
            remove.setClickable(true);
            remove.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    List<String> current = Settings.profileUrls(SettingsActivity.this);
                    current.remove(url);
                    Settings.saveProfileUrls(SettingsActivity.this, current);
                    refreshUrls();
                }
            });
            row.addView(remove);
            urlList.addView(row);
        }
    }

    private void addUrl() {
        String url = urlInput.getText().toString().trim();
        if (url.isEmpty()) {
            Toast.makeText(this, R.string.error_empty_url, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(this, R.string.url_hint, Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> urls = new ArrayList<String>(Settings.profileUrls(this));
        if (!urls.contains(url)) {
            urls.add(url);
            Settings.saveProfileUrls(this, urls);
        }
        urlInput.setText("");
        refreshUrls();
    }

    private View buildLogsCard() {
        LinearLayout card = card(getString(R.string.logs_title));
        Button view = new Button(this);
        view.setText(R.string.view_log);
        view.setTextColor(getColor(R.color.text_primary));
        view.setTextSize(14f);
        view.setAllCaps(false);
        view.setBackgroundResource(R.drawable.btn_secondary);
        view.setStateListAnimator(null);
        view.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLogs();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        lp.topMargin = dp(8);
        card.addView(view, lp);
        Button clear = new Button(this);
        clear.setText(R.string.clear_log);
        clear.setTextColor(getColor(R.color.text_primary));
        clear.setTextSize(14f);
        clear.setAllCaps(false);
        clear.setBackgroundResource(R.drawable.btn_secondary);
        clear.setStateListAnimator(null);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AppLog.clear();
                Toast.makeText(SettingsActivity.this, R.string.log_cleared, Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        lp2.topMargin = dp(8);
        card.addView(clear, lp2);
        return card;
    }

    private void showLogs() {
        android.widget.TextView text = new android.widget.TextView(this);
        text.setText(AppLog.snapshot());
        text.setTextSize(11f);
        text.setTextColor(getColor(R.color.text_primary));
        text.setTypeface(Typeface.MONOSPACE);
        text.setPadding(dp(8), dp(8), dp(8), dp(8));
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(text);
        new AlertDialog.Builder(this)
                .setTitle(R.string.log_title)
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private View buildAboutCard() {
        LinearLayout card = card(getString(R.string.about_title));
        TextView url = body(getString(R.string.about_github));
        url.setTextColor(getColor(R.color.accent));
        card.addView(url);
        Button open = new Button(this);
        open.setText(R.string.about_open);
        open.setTextColor(getColor(R.color.text_primary));
        open.setTextSize(14f);
        open.setAllCaps(false);
        open.setBackgroundResource(R.drawable.btn_secondary);
        open.setStateListAnimator(null);
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent intent = new Intent(Intent.ACTION_VIEW,
                        Uri.parse(getString(R.string.about_github)));
                startActivity(intent);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        lp.topMargin = dp(8);
        card.addView(open, lp);
        return card;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
