package org.unigram.android.translation.donor.config;

import android.content.Context;
import android.content.SharedPreferences;

import org.unigram.android.security.UnigramSecretStore;
import org.telegram.messenger.ApplicationLoader;

import java.util.Locale;
import java.util.Objects;

/** Nagram's translation settings API, backed by the existing Unigram stores. */
public final class ConfigItem {
    public static final int configTypeBool = 0;
    public static final int configTypeInt = 1;
    public static final int configTypeString = 2;
    public static final int configTypeFloat = 6;
    public final String key;
    public final int type;
    public final Object defaultValue;
    private final boolean secret;

    public ConfigItem(String key, int type, Object defaultValue) {
        this.key = key;
        this.type = type;
        this.defaultValue = defaultValue;
        secret = key.toLowerCase(Locale.ROOT).endsWith("key");
    }

    public static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences(
                "nx_nagram_translation", Context.MODE_PRIVATE);
    }

    public String getKey() { return key; }
    public boolean isSecret() { return secret; }
    public boolean Bool() {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) { return preferences().getBoolean(key, (Boolean) defaultValue); }
    }
    public int Int() {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) { return preferences().getInt(key, (Integer) defaultValue); }
    }
    public Float Float() {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) { return preferences().getFloat(key, (Float) defaultValue); }
    }

    public String String() {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) { return readString(); }
    }

    private String readString() {
        if (!secret) return preferences().getString(key, defaultValue.toString());
        try {
            final String slot = "translation_nagram_" + key.toLowerCase(Locale.ROOT);
            String saved = UnigramSecretStore.get(ApplicationLoader.applicationContext, slot);
            final String legacy = key.equals("DeepLTranslateKey") ? "translation_deepl"
                    : key.equals("GoogleCloudTransKey") ? "translation_google_cloud" : null;
            if (saved == null && legacy != null && !preferences().getBoolean("migrated_" + key, false)) {
                String record = UnigramSecretStore.get(ApplicationLoader.applicationContext, legacy);
                if (record != null) {
                    try {
                        org.json.JSONObject json = new org.json.JSONObject(record);
                        if (json.optInt("version") == 1) {
                            saved = json.optString("api_key", "");
                            UnigramSecretStore.put(ApplicationLoader.applicationContext, slot, saved);
                        }
                    } catch (org.json.JSONException ignored) { }
                }
                preferences().edit().putBoolean("migrated_" + key, true).apply();
            }
            return Objects.toString(saved, "");
        } catch (UnigramSecretStore.StoreException ignored) {
            return "";
        }
    }

    public boolean toggleConfigBool() {
        boolean value = !Bool();
        setConfigBool(value);
        return value;
    }

    public void setConfigBool(boolean value) {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) {
            org.unigram.android.security.UnigramDeviceProfile.requireReady();
            save(preferences().edit().putBoolean(key, value));
        }
    }
    public void setConfigInt(int value) {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) {
            org.unigram.android.security.UnigramDeviceProfile.requireReady();
            save(preferences().edit().putInt(key, value));
        }
    }
    public void setConfigFloat(Float value) {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) {
            org.unigram.android.security.UnigramDeviceProfile.requireReady();
            save(preferences().edit().putFloat(key, value));
        }
    }
    public void setConfigString(String value) {
        synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) {
            org.unigram.android.security.UnigramDeviceProfile.requireReady();
            writeString(value);
        }
    }

    private void writeString(String value) {
        value = Objects.toString(value, "");
        if (secret) {
            try {
                UnigramSecretStore.put(ApplicationLoader.applicationContext,
                        "translation_nagram_" + key.toLowerCase(Locale.ROOT), value);
            } catch (UnigramSecretStore.StoreException error) {
                throw new IllegalStateException("Unable to save translation key", error);
            }
            save(preferences().edit().remove(key).putBoolean("migrated_" + key, true));
        } else {
            save(preferences().edit().putString(key, value));
        }
    }

    private static synchronized void save(SharedPreferences.Editor editor) {
        editor.putLong("revision", preferences().getLong("revision", 0) + 1).apply();
        org.unigram.android.translation.UnigramTranslationBridge.settingsChanged();
    }
}
