package org.unigram.android.security;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** SharedPreferences contract with one authenticated, atomic ciphertext per file. */
public final class UnigramEncryptedPreferences implements SharedPreferences {
    private static final ConcurrentMap<String, UnigramEncryptedPreferences> INSTANCES = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, Object> LOAD_LOCKS = new ConcurrentHashMap<>();
    private static final ScheduledExecutorService WRITER = Executors.newSingleThreadScheduledExecutor(r ->
            new Thread(r, "unigram-profile-preferences"));
    private static final long APPLY_DELAY_MS = 40;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final AtomicFile file;
    private final String purpose;
    private final Map<OnSharedPreferenceChangeListener, Boolean> listeners = new WeakHashMap<>();
    private Map<String, Object> values;
    private long generation;
    private long persistedGeneration;
    private long activeGeneration;
    private FutureTask<Boolean> pendingWrite;
    private FutureTask<Boolean> activeWrite;
    private ScheduledFuture<?> scheduledWrite;

    public static SharedPreferences get(Context context, String name, int mode,
                                        Supplier<SharedPreferences> legacy) {
        if (UnigramDeviceProfile.isLocked() || !UnigramDeviceProfile.initialize(context)) {
            return UnigramLockedPreferences.INSTANCE;
        }
        if (name == null || name.isEmpty() || name.length() > 200
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid preference file name");
        }
        if ((mode & Context.MODE_MULTI_PROCESS) != 0) {
            throw new IllegalArgumentException("Unigram encrypted preferences do not support multiple processes");
        }
        UnigramEncryptedPreferences result = INSTANCES.get(name);
        if (result != null) return result;
        // One file loading from disk must not block reads of every other file.
        Object loading = loadLock(name);
        synchronized (loading) {
            if (UnigramDeviceProfile.isLocked()) return UnigramLockedPreferences.INSTANCE;
            result = INSTANCES.get(name);
            if (result == null) {
                try { result = new UnigramEncryptedPreferences(context, name, legacy); }
                catch (UnigramDeviceProfile.LockedException e) { return UnigramLockedPreferences.INSTANCE; }
                INSTANCES.put(name, result);
            }
            return result;
        }
    }

    private static Object loadLock(String name) {
        Object loading = LOAD_LOCKS.get(name);
        if (loading == null) {
            Object candidate = new Object();
            Object previous = LOAD_LOCKS.putIfAbsent(name, candidate);
            loading = previous == null ? candidate : previous;
        }
        return loading;
    }

    private static File directory(Context context) throws java.io.IOException {
        File root = UnigramPrivateStorage.noBackupDirectory(context.getFilesDir(), context.getNoBackupFilesDir());
        File directory = new File(root, "unigram-profile-prefs");
        rejectSymbolicLink(directory);
        if (!directory.getCanonicalFile().equals(directory)) {
            throw new java.io.IOException("Preference directory is outside the private profile");
        }
        return directory;
    }

    private static void rejectSymbolicLink(File file) throws java.io.IOException {
        try {
            if (android.system.Os.readlink(file.getPath()) != null) {
                throw new java.io.IOException("Preference storage contains a symbolic link");
            }
        } catch (android.system.ErrnoException e) {
            if (e.errno != android.system.OsConstants.ENOENT && e.errno != android.system.OsConstants.EINVAL) {
                throw new java.io.IOException(e);
            }
        }
    }

    private static AtomicFile storageFile(File directory, String name) throws java.io.IOException {
        File base = new File(directory, name);
        // AtomicFile may restore .bak or replace .new: validate all three paths first.
        for (String suffix : new String[]{"", ".bak", ".new"}) {
            File file = new File(base.getPath() + suffix);
            rejectSymbolicLink(file);
            if (!file.getCanonicalFile().equals(file) || file.isDirectory()) {
                throw new java.io.IOException("Preference file is outside the private profile");
            }
        }
        return new AtomicFile(base);
    }

    private static String containerBase(File file) {
        String name = file.getName();
        if (name.endsWith(".bak") || name.endsWith(".new")) name = name.substring(0, name.length() - 4);
        return name.matches("[0-9a-f]{64}\\.bin") ? name : null;
    }

    private static byte[] readRaw(File file) throws java.io.IOException {
        // Preflight must not let AtomicFile.openRead rename an unvalidated backup.
        try (java.io.FileInputStream input = new java.io.FileInputStream(file);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() > 16 * 1024 * 1024 + 128 - count) throw new java.io.IOException();
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static byte[] readIndex(AtomicFile index) throws java.io.IOException {
        File backup = new File(index.getBaseFile().getPath() + ".bak");
        return readRaw(backup.exists() ? backup : index.getBaseFile());
    }

    private static void validateIndexNew(AtomicFile index, String name) throws java.io.IOException {
        File temporary = new File(index.getBaseFile().getPath() + ".new");
        if (temporary.exists() && !java.util.Arrays.equals(readRaw(temporary), name.getBytes(StandardCharsets.UTF_8))) {
            throw new java.io.IOException("Unvalidated temporary preference index; file preserved");
        }
    }

    private static byte[] readContainer(AtomicFile file, String purpose) throws java.io.IOException {
        File base = file.getBaseFile();
        File backup = new File(base.getPath() + ".bak");
        File temporary = new File(base.getPath() + ".new");
        byte[] result = null;
        try {
            for (File source : new File[]{base, backup, temporary}) {
                if (!source.exists()) continue;
                byte[] blob = readRaw(source);
                try {
                    boolean importPlaintext = !UnigramDeviceProfile.isProtected(blob)
                            && UnigramEncryptionMode.isEnabling() && UnigramDeviceProfile.canMigrate();
                    byte[] plaintext = importPlaintext ? blob.clone() : UnigramDeviceProfile.open(purpose, blob);
                    try {
                        if (source.equals(temporary) && !UnigramDeviceProfile.isProtected(blob)) {
                            try { decode(plaintext); }
                            catch (Exception e) { throw new java.io.IOException("Unvalidated temporary preference payload; file preserved", e); }
                        }
                    } finally { java.util.Arrays.fill(plaintext, (byte) 0); }
                    // Validate temporary files before AtomicFile can truncate them,
                    // but never publish data from an unfinished transaction.
                    if (source.equals(temporary)) continue;
                    if (result != null) java.util.Arrays.fill(result, (byte) 0);
                    result = blob;
                    blob = null;
                } finally { if (blob != null) java.util.Arrays.fill(blob, (byte) 0); }
            }
            if (result == null) throw new java.io.IOException("Committed preference file is unavailable");
            byte[] selected = result;
            result = null;
            return selected;
        } finally { if (result != null) java.util.Arrays.fill(result, (byte) 0); }
    }

    private UnigramEncryptedPreferences(Context context, String name, Supplier<SharedPreferences> legacy) {
        purpose = "preferences:" + name;
        try {
            boolean rewriteLegacy = false;
            boolean saveInitial = false;
            final byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(name.getBytes(StandardCharsets.UTF_8));
            final StringBuilder encoded = new StringBuilder();
            for (byte b : hash) encoded.append(String.format(java.util.Locale.US, "%02x", b & 255));
            final File directory = directory(context);
            if (!directory.isDirectory() && !directory.mkdirs()) throw new java.io.IOException();
            file = storageFile(directory, encoded + ".bin");
            if (UnigramDeviceProfile.exists(file)) {
                final byte[] blob = readContainer(file, purpose);
                final boolean importPlaintext = !UnigramDeviceProfile.isProtected(blob)
                        && UnigramEncryptionMode.isEnabling() && UnigramDeviceProfile.canMigrate();
                rewriteLegacy = UnigramDeviceProfile.isLegacyRecord(blob);
                final byte[] plaintext = importPlaintext ? blob.clone() : UnigramDeviceProfile.open(purpose, blob);
                try { values = decode(plaintext); }
                finally { java.util.Arrays.fill(plaintext, (byte) 0); }
                saveInitial = importPlaintext;
            } else {
                values = copy(legacy.get().getAll());
                saveInitial = true;
            }
            AtomicFile index = storageFile(directory, encoded + ".name");
            validateIndexNew(index, name);
            if (UnigramDeviceProfile.exists(index)) {
                if (!name.equals(new String(readIndex(index), StandardCharsets.UTF_8))) throw new java.io.IOException();
            } else UnigramDeviceProfile.write(index, name.getBytes(StandardCharsets.UTF_8));
            // Publish the namespace before the first payload write, including after a crash.
            if (saveInitial) save(values);
            // Clear ContextImpl's cached object as well as both legacy XML files.
            final File old = new File(context.getApplicationInfo().dataDir,
                    "shared_prefs/" + name + ".xml");
            final File backup = new File(old.getPath() + ".bak");
            if (old.exists() || backup.exists()) {
                if (!legacy.get().edit().clear().commit()
                        || (old.exists() && !old.delete())
                        || (backup.exists() && !backup.delete())) throw new java.io.IOException();
            }
            if (rewriteLegacy) {
                synchronized (this) {
                    ++generation;
                    enqueueWrite(false);
                }
            }
        } catch (Exception e) {
            UnigramDeviceProfile.fail("preferences-open", e);
            throw new UnigramDeviceProfile.LockedException();
        }
    }

    private static Map<String, Object> copy(Map<String, ?> input) {
        final Map<String, Object> output = new HashMap<>();
        for (Map.Entry<String, ?> entry : input.entrySet()) {
            final Object value = entry.getValue();
            output.put(entry.getKey(), value instanceof Set ? new HashSet<>((Set<?>) value) : value);
        }
        return output;
    }

    private static String hash(String name) throws Exception {
        byte[] value = MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte b : value) result.append(String.format(java.util.Locale.US, "%02x", b & 255));
        return result.toString();
    }

    public static void flushAll() throws Exception {
        for (UnigramEncryptedPreferences preferences : INSTANCES.values()) {
            if (!preferences.edit().commit()) throw new java.io.IOException("Preference write failed");
        }
    }

    public static boolean hasProtectedFiles(Context context) throws java.io.IOException {
        File directory = directory(context);
        File[] files = directory.listFiles();
        if (files == null) {
            if (directory.exists()) throw new java.io.IOException();
            return false;
        }
        for (File file : files) {
            String base = containerBase(file);
            if (base == null) continue;
            storageFile(directory, base);
            try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
                byte[] header = new byte[8];
                if (input.read(header) == header.length && UnigramDeviceProfile.isProtected(header)) return true;
            }
        }
        return false;
    }

    private static Map<String, String> legacyNames(Context context) throws Exception {
        Map<String, String> result = new HashMap<>();
        String[] names = LEGACY_NAMES.split(" ");
        for (String name : names) {
            result.put(hash(name), name);
            for (int account = 0; account < org.telegram.messenger.UserConfig.MAX_ACCOUNT_COUNT; ++account) {
                result.put(hash(name + account), name + account);
                result.put(hash(name + "_" + account), name + "_" + account);
            }
        }
        // PreferenceManager's default name is scoped to this installed package only.
        String defaults = context.getPackageName() + "_preferences";
        result.put(hash(defaults), defaults);
        return result;
    }

    public static void rememberLegacyNames(Context context) throws Exception {
        Map<String, String> names = legacyNames(context);
        for (int account = 0; account < org.telegram.messenger.UserConfig.MAX_ACCOUNT_COUNT; ++account) {
            String name = "ringtones_pref_" + org.telegram.messenger.UserConfig.getInstance(account).getClientUserId();
            names.put(hash(name), name);
        }
        WRITER.submit(() -> {
            // Resolve the entire plan before writing any metadata or a mode request.
            Map<File, String> files = resolveNames(context, names);
            for (Map.Entry<File, String> entry : files.entrySet()) {
                synchronized (loadLock(entry.getValue())) {
                    byte[] blob = readContainer(storageFile(entry.getKey().getParentFile(), entry.getKey().getName()),
                            "preferences:" + entry.getValue());
                    java.util.Arrays.fill(blob, (byte) 0);
                }
            }
            for (Map.Entry<File, String> entry : files.entrySet()) {
                synchronized (loadLock(entry.getValue())) {
                    String encoded = hash(entry.getValue());
                    AtomicFile index = storageFile(entry.getKey().getParentFile(), encoded + ".name");
                    if (!UnigramDeviceProfile.exists(index)) {
                        UnigramDeviceProfile.write(index, entry.getValue().getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
            return null;
        }).get();
    }

    private static Map<File, String> resolveNames(Context context) throws Exception {
        return resolveNames(context, legacyNames(context));
    }

    private static Map<File, String> resolveNames(Context context, Map<String, String> legacy) throws Exception {
        File directory = directory(context);
        File[] files = directory.listFiles();
        Map<File, String> result = new HashMap<>();
        if (files == null) {
            if (directory.exists()) throw new java.io.IOException();
            return result;
        }
        for (File file : files) {
            String base = containerBase(file);
            if (base == null) continue;
            storageFile(directory, base);
            String encoded = base.substring(0, base.length() - 4);
            AtomicFile index = storageFile(directory, encoded + ".name");
            String name = UnigramDeviceProfile.exists(index)
                    ? new String(readIndex(index), StandardCharsets.UTF_8) : legacy.get(encoded);
            if (name == null || !hash(name).equals(encoded)) {
                throw new java.io.IOException("Original preference name is unavailable; files preserved");
            }
            validateIndexNew(index, name);
            result.put(new File(directory, base), name);
        }
        return result;
    }

    static void migrateContainers(Context context) throws Exception {
        if (!UnigramEncryptionMode.isEnabling() && !UnigramEncryptionMode.isDisabling()) return;
        WRITER.submit(() -> {
            Map<File, String> names = resolveNames(context);
            for (Map.Entry<File, String> entry : names.entrySet()) {
                String name = entry.getValue();
                Object loading = loadLock(name);
                synchronized (loading) {
                    AtomicFile file = storageFile(entry.getKey().getParentFile(), entry.getKey().getName());
                    String purpose = "preferences:" + name;
                    byte[] blob = readContainer(file, purpose);
                    byte[] plaintext = UnigramDeviceProfile.isProtected(blob) ? UnigramDeviceProfile.open(purpose, blob)
                            : UnigramDeviceProfile.canMigrate() ? blob.clone() : UnigramDeviceProfile.open(purpose, blob);
                    try {
                        decode(plaintext);
                        UnigramDeviceProfile.write(file, UnigramDeviceProfile.seal(purpose, plaintext));
                    } finally { java.util.Arrays.fill(plaintext, (byte) 0); }
                }
            }
            return null;
        }).get();
    }

    private static final String LEGACY_NAMES = "2voicedrafts_ Notifications articles avatar_constructor background_activity bot_drafts botshare camera chatthemeconfig_ chatthemeconfig_emoji drafts emoji emojithemes_config_ floating_debug google_bug_154855417 groupcallpipconfig hashtag_search_history langconfig logininfo2 mainconfig media_saved_pos unigram-chats-v1 unigram-folder-icons- unigram-general-v1 unigram-push unigram_nagram_translation paint photo_color_palette_ pip_duration_enter pip_duration_leave pip_layout_ pipconfig playback_speed purchases recent_reactions_ replyicons_ restrictedstatuses_ saved_reactions_ saved_tokens saved_tokens_login shapedetector_conf shortcut_widget stats systemConfig themeconfig top_reactions_ uploadinfo userconfig userconfing videoconvert voippipconfig web_recent_search webhistory webview_bots youtubecode bing_translator_config 2botbiometry_ botdownloads_ botlocation_ botemojistatus_ users_save_gallery_exceptions groups_save_gallery_exceptions channels_save_gallery_exceptions com.google.firebase.messaging FirebaseAppHeartBeat FirebaseAppHeartBeatStorage _GRECAPTCHA WebViewChromiumPrefs WebViewProfilePrefsDefault";

    private static byte[] encode(Map<String, Object> input) throws Exception {
        final JSONObject json = new JSONObject();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            final Object value = entry.getValue();
            final JSONArray field = new JSONArray();
            if (value instanceof String) field.put("s").put(value);
            else if (value instanceof Integer) field.put("i").put(value);
            else if (value instanceof Long) field.put("l").put(value.toString());
            else if (value instanceof Float) field.put("f").put(value.toString());
            else if (value instanceof Boolean) field.put("b").put(value);
            else if (value instanceof Set) {
                final JSONArray strings = new JSONArray();
                for (Object string : (Set<?>) value) {
                    if (!(string instanceof String)) throw new java.io.IOException();
                    strings.put(string);
                }
                field.put("ss").put(strings);
            } else throw new java.io.IOException();
            json.put(entry.getKey(), field);
        }
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, Object> decode(byte[] bytes) throws Exception {
        final JSONObject json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        final Map<String, Object> result = new HashMap<>();
        final java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            final String key = keys.next();
            final JSONArray field = json.getJSONArray(key);
            if (field.length() != 2) throw new java.io.IOException();
            final Object value;
            switch (field.getString(0)) {
                case "s": value = field.getString(1); break;
                case "i": value = field.getInt(1); break;
                case "l": value = Long.parseLong(field.getString(1)); break;
                case "f": value = Float.parseFloat(field.getString(1)); break;
                case "b": value = field.getBoolean(1); break;
                case "ss":
                    final Set<String> strings = new HashSet<>();
                    final JSONArray list = field.getJSONArray(1);
                    for (int i = 0; i < list.length(); ++i) strings.add(list.getString(i));
                    value = strings;
                    break;
                default: throw new java.io.IOException();
            }
            result.put(key, value);
        }
        return result;
    }

    private void save(Map<String, Object> snapshot) throws Exception {
        final byte[] plaintext = encode(snapshot);
        try { UnigramDeviceProfile.write(file, UnigramDeviceProfile.seal(purpose, plaintext)); }
        finally { java.util.Arrays.fill(plaintext, (byte) 0); }
    }

    @Override public synchronized Map<String, ?> getAll() { return copy(values); }
    @Override public synchronized String getString(String key, String def) {
        return values.containsKey(key) ? (String) values.get(key) : def;
    }
    @SuppressWarnings("unchecked")
    @Override public synchronized Set<String> getStringSet(String key, Set<String> def) {
        return values.containsKey(key)
                ? new HashSet<>((Set<String>) values.get(key)) : def;
    }
    @Override public synchronized int getInt(String key, int def) {
        return values.containsKey(key) ? (Integer) values.get(key) : def;
    }
    @Override public synchronized long getLong(String key, long def) {
        return values.containsKey(key) ? (Long) values.get(key) : def;
    }
    @Override public synchronized float getFloat(String key, float def) {
        return values.containsKey(key) ? (Float) values.get(key) : def;
    }
    @Override public synchronized boolean getBoolean(String key, boolean def) {
        return values.containsKey(key) ? (Boolean) values.get(key) : def;
    }
    @Override public synchronized boolean contains(String key) { return values.containsKey(key); }
    @Override public Editor edit() { return new Edit(); }
    @Override public synchronized void registerOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener listener) { listeners.put(listener, true); }
    @Override public synchronized void unregisterOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener listener) { listeners.remove(listener); }

    private static Future<Boolean> completed(boolean value) {
        final FutureTask<Boolean> result = new FutureTask<>(() -> value);
        result.run();
        return result;
    }

    /** Called with this file's monitor held. A pending task covers the next snapshot. */
    private Future<Boolean> enqueueWrite(boolean synchronous) {
        final long version = generation;
        if (persistedGeneration >= version) return completed(true);
        if (pendingWrite == null) {
            if (activeWrite != null && activeGeneration >= version) return activeWrite;
            pendingWrite = new FutureTask<>(this::persistPending);
            if (synchronous) WRITER.execute(pendingWrite);
            else scheduledWrite = WRITER.schedule(pendingWrite, APPLY_DELAY_MS, TimeUnit.MILLISECONDS);
        } else if (synchronous && scheduledWrite != null) {
            scheduledWrite.cancel(false);
            scheduledWrite = null;
            // FutureTask executes once even if the scheduled callback just started.
            WRITER.execute(pendingWrite);
        }
        return pendingWrite;
    }

    private boolean persistPending() {
        try {
            final Map<String, Object> snapshot;
            final long savedVersion;
            synchronized (this) {
                activeWrite = pendingWrite;
                pendingWrite = null;
                scheduledWrite = null;
                snapshot = copy(values);
                savedVersion = activeGeneration = generation;
            }
            UnigramDeviceProfile.requireAvailable();
            save(snapshot);
            synchronized (this) { persistedGeneration = savedVersion; }
            return true;
        } catch (Exception e) {
            UnigramDeviceProfile.fail("preferences-write", e);
            return false;
        } finally {
            synchronized (this) { activeWrite = null; }
        }
    }

    private final class Edit implements Editor {
        private final Map<String, Object> changes = new HashMap<>();
        private boolean clear;
        private boolean silent;
        @Override public Editor putString(String key, String value) { changes.put(key, value); return this; }
        @Override public Editor putStringSet(String key, Set<String> value) {
            changes.put(key, value == null ? null : new HashSet<>(value)); return this;
        }
        @Override public Editor putInt(String key, int value) { changes.put(key, value); return this; }
        @Override public Editor putLong(String key, long value) { changes.put(key, value); return this; }
        @Override public Editor putFloat(String key, float value) { changes.put(key, value); return this; }
        @Override public Editor putBoolean(String key, boolean value) { changes.put(key, value); return this; }
        @Override public Editor remove(String key) { changes.put(key, null); return this; }
        @Override public Editor clear() { clear = true; return this; }
        @Override public void apply() { submit(false); }
        @Override public boolean commit() {
            try { return submit(true).get(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            catch (Exception e) { return false; }
        }
        private Future<Boolean> submit(boolean synchronous) {
            final Set<String> changed = new HashSet<>();
            final ArrayList<OnSharedPreferenceChangeListener> notify;
            final Future<Boolean> result;
            synchronized (UnigramEncryptedPreferences.this) {
                try { UnigramDeviceProfile.requireAvailable(); }
                catch (UnigramDeviceProfile.LockedException e) {
                    return completed(false);
                }
                if (clear) {
                    changed.addAll(values.keySet());
                    values.clear();
                }
                for (Map.Entry<String, Object> entry : changes.entrySet()) {
                    final Object before = values.get(entry.getKey());
                    if (entry.getValue() == null) values.remove(entry.getKey());
                    else values.put(entry.getKey(), entry.getValue());
                    if (!java.util.Objects.equals(before, entry.getValue())) changed.add(entry.getKey());
                }
                if (!changed.isEmpty()) ++generation;
                result = enqueueWrite(synchronous);
                notify = new ArrayList<>(listeners.keySet());
                changes.clear();
                clear = false;
            }
            if (!silent && !changed.isEmpty() && !notify.isEmpty()) MAIN.post(() -> {
                for (OnSharedPreferenceChangeListener listener : notify) {
                    if (listener != null) for (String key : changed) {
                        listener.onSharedPreferenceChanged(UnigramEncryptedPreferences.this, key);
                    }
                }
            });
            return result;
        }
    }

    public boolean commitSilently(Map<String, ?> changes) {
        Edit edit = new Edit();
        edit.changes.putAll(changes);
        edit.silent = true;
        return edit.commit();
    }

    public void publishChanges(Set<String> changed) {
        publishChanges(changed, null);
    }

    public void publishChanges(Set<String> changed, OnSharedPreferenceChangeListener excluded) {
        final ArrayList<OnSharedPreferenceChangeListener> notify;
        synchronized (this) { notify = new ArrayList<>(listeners.keySet()); }
        notify.remove(excluded);
        MAIN.post(() -> {
            for (OnSharedPreferenceChangeListener listener : notify) {
                if (listener != null) for (String key : changed) {
                    listener.onSharedPreferenceChanged(UnigramEncryptedPreferences.this, key);
                }
            }
        });
    }
}
