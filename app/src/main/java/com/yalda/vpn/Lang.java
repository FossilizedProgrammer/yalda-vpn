package com.yalda.vpn;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import java.util.Locale;

/** In-app language choice. The choice lives in Settings; English is the default. */
public final class Lang {
    public static final String[] CODES = new String[] {"en", "fa", "ru", "es", "zh"};
    public static final String[] LABELS = new String[] {"English", "فارسی", "Русский", "Español", "中文"};

    private Lang() {}

    public static String current(Context context) {
        return Settings.language(context);
    }

    /** Wraps a base context so every resource lookup uses the chosen language. */
    public static Context wrap(Context base) {
        String code = current(base);
        Locale locale = new Locale(code);
        Locale.setDefault(locale);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(locale);
        config.setLayoutDirection(locale);
        int direction = "fa".equals(code)
                ? Configuration.SCREENLAYOUT_LAYOUTDIR_RTL
                : Configuration.SCREENLAYOUT_LAYOUTDIR_LTR;
        config.screenLayout = (config.screenLayout & ~Configuration.SCREENLAYOUT_LAYOUTDIR_MASK) | direction;
        return base.createConfigurationContext(config);
    }

    public static void apply(Activity activity, String code) {
        if (code.equals(current(activity))) {
            return;
        }
        Settings.setLanguage(activity, code);
        activity.recreate();
    }

    public static int indexOf(String code) {
        for (int i = 0; i < CODES.length; i++) {
            if (CODES[i].equals(code)) {
                return i;
            }
        }
        return 0;
    }
}
