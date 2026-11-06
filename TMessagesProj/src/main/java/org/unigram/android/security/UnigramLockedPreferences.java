package org.unigram.android.security;

import android.content.SharedPreferences;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

/** Lets Android's early content providers initialize without reading or modifying a locked profile. */
final class UnigramLockedPreferences implements SharedPreferences, SharedPreferences.Editor {
    static final UnigramLockedPreferences INSTANCE = new UnigramLockedPreferences();
    private UnigramLockedPreferences() { }
    @Override public Map<String, ?> getAll() { return Collections.emptyMap(); }
    @Override public String getString(String key, String def) { return def; }
    @Override public Set<String> getStringSet(String key, Set<String> def) { return def; }
    @Override public int getInt(String key, int def) { return def; }
    @Override public long getLong(String key, long def) { return def; }
    @Override public float getFloat(String key, float def) { return def; }
    @Override public boolean getBoolean(String key, boolean def) { return def; }
    @Override public boolean contains(String key) { return false; }
    @Override public Editor edit() { return this; }
    @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { }
    @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { }
    @Override public Editor putString(String key, String value) { return this; }
    @Override public Editor putStringSet(String key, Set<String> value) { return this; }
    @Override public Editor putInt(String key, int value) { return this; }
    @Override public Editor putLong(String key, long value) { return this; }
    @Override public Editor putFloat(String key, float value) { return this; }
    @Override public Editor putBoolean(String key, boolean value) { return this; }
    @Override public Editor remove(String key) { return this; }
    @Override public Editor clear() { return this; }
    @Override public boolean commit() { return false; }
    @Override public void apply() { }
}
