package com.yalda.vpn;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;

/** Battery optimisation: Android may stop the VPN to save power unless the app is exempt. */
public final class Battery {
    private Battery() {}

    public static boolean isExempt(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (Exception e) {
            return true;
        }
    }

    /** Opens the system dialog for this app, or the battery-optimisation list as a fallback. */
    public static void openSettings(Context context) {
        Intent intent = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        if (intent.resolveActivity(context.getPackageManager()) == null) {
            intent = new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        }
        try {
            context.startActivity(intent);
        } catch (Exception ignored) {
        }
    }
}
