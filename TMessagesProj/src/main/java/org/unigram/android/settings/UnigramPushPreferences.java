package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;
import org.telegram.messenger.ApplicationLoader;

public final class UnigramPushPreferences {
    private UnigramPushPreferences() {}

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("nx-push", Context.MODE_PRIVATE);
    }

    public static String get(String key) {
        return preferences().getString(key, "");
    }

    public static void put(String key, String value) {
        preferences().edit().putString(key, value).commit();
    }
}
