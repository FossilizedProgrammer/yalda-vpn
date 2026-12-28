package com.yalda.vpn;

import android.util.Log;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Keeps a small in-memory log that the user can read from the settings screen. */
public final class AppLog {
    private static final int MAX_LINES = 300;
    private static final List<String> lines = new ArrayList<String>();
    private static final SimpleDateFormat FORMAT =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private AppLog() {}

    public static synchronized void d(String tag, String message) {
        android.util.Log.d(tag, message);
        append("D", tag, message);
    }

    public static synchronized void w(String tag, String message) {
        android.util.Log.w(tag, message);
        append("W", tag, message);
    }

    public static synchronized void w(String tag, String message, Throwable throwable) {
        android.util.Log.w(tag, message, throwable);
        append("W", tag, message);
        if (throwable != null) {
            append("W", tag, android.util.Log.getStackTraceString(throwable));
        }
    }

    public static synchronized void e(String tag, String message) {
        android.util.Log.e(tag, message);
        append("E", tag, message);
    }

    public static synchronized void e(String tag, String message, Throwable throwable) {
        android.util.Log.e(tag, message, throwable);
        append("E", tag, message);
        if (throwable != null) {
            append("E", tag, Log.getStackTraceString(throwable));
        }
    }

    public static synchronized String snapshot() {
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            builder.append(line).append('\n');
        }
        return builder.toString();
    }

    public static synchronized void clear() {
        lines.clear();
    }

    private static void append(String level, String tag, String message) {
        String time = FORMAT.format(new Date());
        String entry = time + " " + level + " " + tag + ": " + message;
        lines.add(entry);
        while (lines.size() > MAX_LINES) {
            lines.remove(0);
        }
    }
}