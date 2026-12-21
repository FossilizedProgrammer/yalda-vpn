package com.yalda.vpn;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Picks the apps that bypass the VPN. */
public class SplitTunnelActivity extends Activity {
    private LinearLayout list;
    private final List<CheckBox> boxes = new ArrayList<CheckBox>();
    private final List<String> packages = new ArrayList<String>();

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Set<String> selected = Settings.splitApps(this);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundResource(R.drawable.bg_screen);
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bg.setImageResource(R.drawable.bg_space);
        frame.addView(bg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(18), dp(18), dp(18), dp(24));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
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
        header.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView title = new TextView(this);
        title.setText(R.string.split_title);
        title.setTextSize(21f);
        title.setTextColor(getColor(R.color.text_primary));
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setPadding(dp(8), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button save = new Button(this);
        save.setText(R.string.split_save);
        save.setTextColor(getColor(R.color.text_primary));
        save.setTextSize(14f);
        save.setAllCaps(false);
        save.setBackgroundResource(R.drawable.btn_secondary);
        save.setStateListAnimator(null);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveSelection();
            }
        });
        header.addView(save, new LinearLayout.LayoutParams(dp(96), dp(42)));
        column.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setPadding(0, dp(10), 0, 0);
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(14), dp(8), dp(14), dp(8));
        list = card;
        scroll.addView(card);
        column.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        frame.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);

        loadApps(selected);
    }

    private void loadApps(final Set<String> selected) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                PackageManager pm = getPackageManager();
                List<ApplicationInfo> installed = pm.getInstalledApplications(0);
                final List<String[]> entries = new ArrayList<String[]>();
                for (ApplicationInfo info : installed) {
                    String pkg = info.packageName;
                    if (pkg == null || pkg.equals(getPackageName())) {
                        continue;
                    }
                    boolean hasInternet = pm.checkPermission(Manifest.permission.INTERNET, pkg)
                            == PackageManager.PERMISSION_GRANTED;
                    if (!hasInternet && !selected.contains(pkg)) {
                        continue;
                    }
                    CharSequence label = pm.getApplicationLabel(info);
                    entries.add(new String[] {pkg, label == null ? pkg : label.toString()});
                }
                Collections.sort(entries, new Comparator<String[]>() {
                    @Override
                    public int compare(String[] a, String[] b) {
                        return a[1].toLowerCase(Locale.getDefault())
                                .compareTo(b[1].toLowerCase(Locale.getDefault()));
                    }
                });
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        renderApps(entries, selected);
                    }
                });
            }
        }, "yalda-apps").start();
    }

    private void renderApps(List<String[]> entries, Set<String> selected) {
        list.removeAllViews();
        boxes.clear();
        packages.clear();
        for (String[] entry : entries) {
            CheckBox box = new CheckBox(this);
            box.setText(entry[1] + "\n" + entry[0]);
            box.setTextSize(13f);
            box.setTextColor(getColor(R.color.text_primary));
            box.setPadding(dp(6), dp(8), dp(6), dp(8));
            box.setChecked(selected.contains(entry[0]));
            list.addView(box);
            boxes.add(box);
            packages.add(entry[0]);
        }
    }

    private void saveSelection() {
        Set<String> chosen = new HashSet<String>();
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.get(i).isChecked()) {
                chosen.add(packages.get(i));
            }
        }
        Settings.setSplitApps(this, chosen);
        finish();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
