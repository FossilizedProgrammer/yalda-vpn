package com.yalda.vpn;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Support page: Monero QR code, address and copy button, like Niloofar VPN. */
public class DonateActivity extends Activity {
    private static final String MONERO_ADDRESS =
            "43QRPZJCEVZcyRouhmyKrNi7faNs5RiaC3CZMh32F8tgha6bDz1GPwGJjyVzajY1udKyYfWL6W5q8i6J9TYNYeB2GMXmCsh";
    private static final int GOLD = Color.parseColor("#F5C451");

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

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(18), dp(20), dp(28));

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
        title.setText(R.string.donate_button);
        title.setTextSize(21f);
        title.setTextColor(getColor(R.color.text_primary));
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setPadding(dp(8), 0, 0, 0);
        header.addView(title);
        column.addView(header);

        TextView heading = new TextView(this);
        heading.setText(R.string.donate_heading);
        heading.setTextSize(23f);
        heading.setTextColor(GOLD);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(0, dp(18), 0, dp(8));
        column.addView(heading);

        TextView heart = new TextView(this);
        heart.setText("\u2665");
        heart.setTextSize(20f);
        heart.setTextColor(GOLD);
        heart.setGravity(Gravity.CENTER);
        heart.setPadding(0, 0, 0, dp(8));
        column.addView(heart);

        TextView thanks = new TextView(this);
        thanks.setText(R.string.donate_thanks);
        thanks.setTextSize(14f);
        thanks.setTextColor(getColor(R.color.text_muted));
        thanks.setGravity(Gravity.CENTER);
        thanks.setLineSpacing(dp(4), 1f);
        thanks.setPadding(dp(8), 0, dp(8), dp(12));
        column.addView(thanks);

        LinearLayout qrCard = new LinearLayout(this);
        qrCard.setOrientation(LinearLayout.VERTICAL);
        qrCard.setGravity(Gravity.CENTER);
        qrCard.setBackgroundColor(Color.WHITE);
        ImageView qr = new ImageView(this);
        qr.setImageResource(R.drawable.donate_monero_qr);
        qr.setContentDescription(getString(R.string.donate_qr));
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qr.setPadding(dp(10), dp(10), dp(10), dp(10));
        qrCard.addView(qr, new LinearLayout.LayoutParams(dp(240), dp(240)));
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        qrLp.topMargin = dp(6);
        column.addView(qrCard, qrLp);

        LinearLayout addressCard = new LinearLayout(this);
        addressCard.setOrientation(LinearLayout.VERTICAL);
        addressCard.setBackgroundResource(R.drawable.bg_card);
        addressCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(18);
        addressCard.setLayoutParams(cardLp);

        TextView label = new TextView(this);
        label.setText(R.string.donate_address_label);
        label.setTextSize(12f);
        label.setTextColor(GOLD);
        label.setLetterSpacing(0.08f);
        label.setGravity(Gravity.CENTER);
        addressCard.addView(label);

        final TextView address = new TextView(this);
        address.setText(MONERO_ADDRESS);
        address.setTextSize(12f);
        address.setTypeface(Typeface.MONOSPACE);
        address.setTextColor(getColor(R.color.text_primary));
        address.setGravity(Gravity.CENTER);
        address.setTextIsSelectable(true);
        address.setLineSpacing(dp(3), 1f);
        address.setPadding(0, dp(10), 0, dp(12));
        addressCard.addView(address);

        Button copy = new Button(this);
        copy.setText(R.string.donate_copy);
        copy.setTextSize(14f);
        copy.setAllCaps(false);
        copy.setTextColor(getColor(R.color.text_primary));
        copy.setBackgroundResource(R.drawable.btn_secondary);
        copy.setStateListAnimator(null);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager clipboard =
                        (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("Monero address", MONERO_ADDRESS));
                }
                Toast.makeText(DonateActivity.this, R.string.donate_copied, Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        copyLp.topMargin = dp(4);
        addressCard.addView(copy, copyLp);

        column.addView(addressCard);

        TextView hint = new TextView(this);
        hint.setText(R.string.donate_hint);
        hint.setTextSize(12f);
        hint.setTextColor(getColor(R.color.text_muted));
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(14), 0, 0);
        column.addView(hint);

        scroll.addView(column);
        frame.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
