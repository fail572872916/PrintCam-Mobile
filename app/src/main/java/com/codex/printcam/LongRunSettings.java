package com.codex.printcam;

import android.content.Context;

final class LongRunSettings {
    private static final String PREFS = "long_run_settings";
    private static final String KEY_ENABLED = "enabled";

    private LongRunSettings() {}

    static boolean isEnabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, enabled).apply();
    }
}
