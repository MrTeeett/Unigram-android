package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;

import java.util.HashMap;
import java.util.Map;

public final class UnigramGeneralSettings {
    private static final JSONObject CATALOG;
    private static final Map<String, JSONObject> OPTIONS = new HashMap<>();

    static {
        try {
            CATALOG = new JSONObject(UnigramGeneralCatalog.JSON);
            JSONArray groups = CATALOG.getJSONArray("groups");
            for (int i = 0; i < groups.length(); i++) {
                JSONArray rows = groups.getJSONObject(i).getJSONArray("settings");
                for (int j = 0; j < rows.length(); j++) {
                    JSONObject row = rows.getJSONObject(j);
                    OPTIONS.put(row.getString("key"), row);
                }
            }
        } catch (JSONException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private UnigramGeneralSettings() {}

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences(
                "nx-general-v1", Context.MODE_PRIVATE);
    }

    public static JSONArray groups() {
        return CATALOG.optJSONArray("groups");
    }

    public static JSONObject metadata(String key) {
        JSONObject result = OPTIONS.get(key);
        if (result == null) throw new IllegalArgumentException("Unknown general setting: " + key);
        return result;
    }

    public static boolean available(String key) {
        JSONArray platforms = metadata(key).optJSONArray("implemented");
        for (int i = 0; i < platforms.length(); i++) {
            if ("android".equals(platforms.optString(i))) return true;
        }
        return false;
    }

    public static boolean bool(String key) {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) { return readBoolean(key); }
    }

    /** Display-only read without the global synchronization writer lock. */
    public static boolean boolForDisplay(String key) { return readBoolean(key); }

    private static boolean readBoolean(String key) {
        boolean fallback = metadata(key).optBoolean("default");
        if (ApplicationLoader.applicationContext == null) return fallback;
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
            return value >= 0 && value < row.optJSONObject("choices").optJSONArray("en").length()
                    ? value : fallback;
        } catch (ClassCastException e) {
            return fallback;
        }
    }

    public static String text(String key) {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) { return readText(key); }
    }

    public static String textForDisplay(String key) { return readText(key); }

    private static String readText(String key) {
        String fallback = "CustomTitle".equals(key) ? "Unigram" : metadata(key).optString("default");
        if (ApplicationLoader.applicationContext == null) return fallback;
        try {
            String value = preferences().getString(key, fallback);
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
        if (!available(key)) throw new IllegalArgumentException("Unavailable general setting: " + key);
        SharedPreferences.Editor edit = preferences().edit();
        switch (row.optString("type")) {
            case "boolean":
                if (!(value instanceof Boolean)) throw new IllegalArgumentException(key);
                edit.putBoolean(key, (Boolean) value);
                break;
            case "choice":
                if (!(value instanceof Integer)) throw new IllegalArgumentException(key);
                int selected = (Integer) value;
                if (selected < 0 || selected >= row.optJSONObject("choices").optJSONArray("en").length()) {
                    throw new IllegalArgumentException(key);
                }
                edit.putInt(key, selected);
                break;
            case "text":
                if (!(value instanceof String)) throw new IllegalArgumentException(key);
                String text = ((String) value).trim();
                if (text.length() > 1024 || text.indexOf('\0') >= 0) throw new IllegalArgumentException(key);
                if (key.equals("customSavePath") && (!text.isEmpty()
                        && (!text.matches("[A-Za-z0-9._ -]{1,255}") || text.equals(".") || text.equals("..")))) {
                    throw new IllegalArgumentException(key);
                }
                if (key.equals("MtProtoTimezoneOffset")) {
                    if (MtProtoMetadata.isInvalidTimezoneOffsetInput(text, text)) throw new IllegalArgumentException(key);
                    text = MtProtoMetadata.normalizeTimezoneOffsetForStorage(text);
                } else if (key.startsWith("MtProto")) {
                    text = MtProtoMetadata.sanitizeCustomValue(text, row.optString("default"));
                }
                edit.putString(key, text);
                break;
            default:
                throw new IllegalArgumentException(key);
        }
        edit.apply();
    }

    public static boolean russian() {
        return LocaleController.getInstance().getCurrentLocale().getLanguage().equals("ru");
    }

    public static String localized(JSONObject labels) {
        return labels.optString(russian() ? "ru" : "en", labels.optString("en"));
    }

    public static String title() {
        return russian() ? "Основные" : "General";
    }
}
