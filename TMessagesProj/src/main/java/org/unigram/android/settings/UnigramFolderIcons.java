package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;
import org.telegram.messenger.ApplicationLoader;

public final class UnigramFolderIcons {
    private UnigramFolderIcons() {}

    private static SharedPreferences preferences(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences("nx-folder-icons-" + account, Context.MODE_PRIVATE);
    }

    public static String get(int account, int id) {
        return preferences(account).getString(Integer.toString(id), null);
    }

    public static void put(int account, int id, String icon) {
        preferences(account).edit().putString(Integer.toString(id), icon).apply();
    }
    public static void remove(int account, int filterId) {
        preferences(account).edit().remove(Integer.toString(filterId)).apply();
    }

    public static void clear(int account) {
        preferences(account).edit().clear().apply();
    }
}
