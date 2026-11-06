package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.unigram.android.translation.donor.config.ConfigItem;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;

import java.util.HashMap;
import java.util.Map;

public final class UnigramChatSettings {
    private static final JSONObject CATALOG;
    private static final Map<String, JSONObject> OPTIONS = new HashMap<>();

    static {
        try {
            CATALOG = new JSONObject(UnigramChatCatalog.JSON);
            JSONArray groups = CATALOG.getJSONArray("groups");
            for (int i = 0; i < groups.length(); i++) {
                JSONArray rows = groups.getJSONObject(i).getJSONArray("settings");
                for (int j = 0; j < rows.length(); j++) {
                    JSONObject row = rows.getJSONObject(j);
                    if ("LocalTranscriptionThreads".equals(row.getString("key"))) {
                        JSONObject description = row.getJSONObject("description");
                        description.put("ru", description.getString("ru").replace(" Действует и на CPU-часть работы в режиме GPU.", ""));
                        description.put("en", description.getString("en").replace(" Also applies to CPU work in GPU mode.", ""));
                    }
                    OPTIONS.put(row.getString("key"), row);
                }
            }
        } catch (JSONException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private UnigramChatSettings() {}

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences(
                "nx-chats-v1", Context.MODE_PRIVATE);
    }

    public static JSONArray groups() {
        return CATALOG.optJSONArray("groups");
    }

    public static JSONObject metadata(String key) {
        JSONObject result = OPTIONS.get(key);
        if (result == null) throw new IllegalArgumentException("Unknown chat setting: " + key);
        return result;
    }

    public static void addChangeListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences().registerOnSharedPreferenceChangeListener(listener);
    }

    public static void removeChangeListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences().unregisterOnSharedPreferenceChangeListener(listener);
    }

    public static boolean available(String key) {
        JSONArray platforms = metadata(key).optJSONArray("implemented");
        for (int i = 0; i < platforms.length(); i++) {
            if ("android".equals(platforms.optString(i))) return true;
        }
        return false;
    }

    public static boolean bool(String key) {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) { return readBoolean(key, false); }
    }

    /** Display-only read of in-memory preferences; transactional callers use bool(). */
    public static boolean boolForDisplay(String key) { return readBoolean(key, true); }

    private static boolean readBoolean(String key, boolean forDisplay) {
        boolean fallback = metadata(key).optBoolean("default");
        if (ApplicationLoader.applicationContext == null) return fallback;
        if (key.equals("showTranslate")) {
            ConfigItem item = org.unigram.android.translation.donor.NekoConfig.showTranslate;
            return forDisplay ? ConfigItem.preferences().getBoolean(item.key, (Boolean) item.defaultValue) : item.Bool();
        }
        try {
            return preferences().getBoolean(key, fallback);
        } catch (ClassCastException e) {
            return fallback;
        }
    }

    public static int integer(String key) {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) { return readInteger(key); }
    }

    public static int integerForDisplay(String key) { return readInteger(key); }

    private static int readInteger(String key) {
        JSONObject row = metadata(key);
        int fallback = row.optInt("default");
        if (ApplicationLoader.applicationContext == null) return fallback;
        try {
            int value = preferences().getInt(key, fallback);
            return validChoice(row, value) ? value : fallback;
        } catch (ClassCastException e) {
            return fallback;
        }
    }

    public static String text(String key) {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) { return readText(key); }
    }

    public static String textForDisplay(String key) { return readText(key); }

    private static String readText(String key) {
        String fallback = metadata(key).optString("default");
        if (ApplicationLoader.applicationContext == null) return fallback;
        try {
            String value = preferences().getString(key, fallback);
            if (key.equals("MessageHistoryLimitMB") && !validHistoryLimit(value)) return fallback;
            return value != null && value.length() <= 1024 && value.indexOf('\0') < 0 ? value : fallback;
        } catch (ClassCastException e) {
            return fallback;
        }
    }

    public static void set(String key, Object value) {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            org.unigram.android.security.UnigramDeviceProfile.requireReady();
            setLocked(key, value);
        }
    }

    private static void setLocked(String key, Object value) {
        JSONObject row = metadata(key);
        if (!available(key)) throw new IllegalArgumentException("Unavailable chat setting: " + key);
        SharedPreferences.Editor edit = preferences().edit();
        switch (row.optString("type")) {
            case "boolean":
                if (!(value instanceof Boolean)) throw new IllegalArgumentException(key);
                if (key.equals("showTranslate")) {
                    org.unigram.android.translation.donor.NekoConfig.showTranslate.setConfigBool((Boolean) value);
                    return;
                }
                edit.putBoolean(key, (Boolean) value);
                break;
            case "choice":
                if (!(value instanceof Integer)) throw new IllegalArgumentException(key);
                int selected = (Integer) value;
                if (!validChoice(row, selected)) {
                    throw new IllegalArgumentException(key);
                }
                edit.putInt(key, selected);
                break;
            case "text":
                if (!(value instanceof String)) throw new IllegalArgumentException(key);
                String text = ((String) value).trim();
                if (text.length() > 1024 || text.indexOf('\0') >= 0) throw new IllegalArgumentException(key);
                if (key.equals("MessageHistoryLimitMB")) {
                    if (!validHistoryLimit(text)) throw new IllegalArgumentException(key);
                    text = Integer.toString(Integer.parseInt(text));
                }
                edit.putString(key, text);
                break;
            default:
                throw new IllegalArgumentException(key);
        }
        edit.apply();
        if (key.equals("MessageHistoryLimitMB") || key.equals("MessageHistoryRetention")) {
            org.unigram.android.history.UnigramMessageHistory.settingsChanged();
        }
    }

    private static boolean validChoice(JSONObject row, int value) {
        JSONArray values = row.optJSONArray("values");
        if (values == null) return false;
        for (int i = 0; i < values.length(); i++) {
            if (values.optInt(i) == value) return true;
        }
        return false;
    }

    private static boolean validHistoryLimit(String value) {
        try {
            int limit = Integer.parseInt(value);
            return limit >= 1 && limit <= 256;
        } catch (NumberFormatException invalid) { return false; }
    }

    public static boolean russian() {
        return LocaleController.getInstance().getCurrentLocale().getLanguage().equals("ru");
    }

    public static String localized(JSONObject labels) {
        return labels.optString(russian() ? "ru" : "en", labels.optString("en"));
    }

    public static String title() {
        return russian() ? "Чаты" : "Chats";
    }
}
