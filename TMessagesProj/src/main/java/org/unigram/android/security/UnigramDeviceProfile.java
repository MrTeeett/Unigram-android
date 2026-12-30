package org.unigram.android.security;

import android.annotation.TargetApi;
import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.telegram.messenger.ApplicationLoader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Protects the session, private preferences and SQLCipher key with Android Keystore. */
public final class UnigramDeviceProfile {
    private static final Object LOCK = new Object();
    private static final String ALIAS = "unigram.profile.aes_gcm.v1";
    private static final byte[] MAGIC = {'U', 'G', 'P', 'F', 0, 0, 0, 1};
    private static final byte[] RECORD_V2 = {'U', 'G', 'P', 'F', 0, 0, 0, 2};
    private static final byte[] READY_V2 = {'U', 'G', 'P', 'R', 0, 0, 0, 2};
    private static final byte[] READY_V3 = {'U', 'G', 'P', 'R', 0, 0, 0, 3};
    private static final byte[] READY_V4 = {'U', 'G', 'P', 'R', 0, 0, 0, 4};
    private static final Pattern DATACENTER_CONFIG = Pattern.compile("dc-?[0-9]{1,10}conf\\.dat");
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static SecretKey master;
    private static SecretKey recordKey;
    private static byte[] databaseKey;
    private static volatile boolean initialized;
    private static volatile boolean locked;
    private static volatile boolean ready;
    private static volatile boolean preparing;
    private static volatile boolean legacyMigration;
    private static volatile boolean datacenterMigration;
    private static volatile boolean privateFileMigration;
    private static volatile String progress = "Подготовка защиты профиля…";

    public static final String ERROR_TEXT = "Профиль Unigram защищён ключом этого устройства. "
            + "Ключ недоступен или данные повреждены. Разблокируйте устройство и повторите запуск. "
            + "Копия данных с другого телефона не откроется. Файлы сохранены. "
            + "Для перехода с прежней тестовой сборки сохраните нужные данные и очистите данные приложения.";

    public static final class LockedException extends SecurityException {
        public LockedException() { super(ERROR_TEXT); }
    }

    private UnigramDeviceProfile() { }

    public static boolean initialize(Context context) {
        // Cached preference reads must never wait behind a StrongBox operation.
        if (initialized) return !locked;
        synchronized (LOCK) {
            if (initialized) return !locked;
            if (locked) return false;
            try {
                if (context == null) {
                    throw new LockedException();
                }
                rejectUnsupportedProfile(context);
                final AtomicFile keyFile = new AtomicFile(
                        new File(context.getFilesDir(), "unigram-device-profile.key"));
                final boolean protectedProfile = exists(keyFile) || hasProtectedFiles(context.getFilesDir())
                        || UnigramEncryptedPreferences.hasProtectedFiles(context);
                if (!UnigramEncryptionMode.load(context, protectedProfile)) return false;
                if (!UnigramEncryptionMode.isEnabled()) {
                    initialized = true;
                    ready = true;
                    legacyMigration = true;
                    return true;
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) throw new LockedException();
                UnigramEncryptedMedia.removeLegacyKeys(context.getCacheDir());
                final KeyStore store = KeyStore.getInstance("AndroidKeyStore");
                store.load(null);
                final java.security.Key existing = store.getKey(ALIAS, null);
                final boolean hasFile = exists(keyFile);
                if (hasFile && !(existing instanceof SecretKey)) throw new LockedException();
                // Never create a key over protected data whose marker was removed.
                if (!hasFile && protectedProfile) throw new LockedException();
                master = existing instanceof SecretKey ? (SecretKey) existing : generateMaster(context);
                if (hasFile) {
                    databaseKey = decryptLegacy("database-key", read(keyFile));
                    if (databaseKey.length != 32) throw new LockedException();
                } else {
                    databaseKey = new byte[32];
                    new SecureRandom().nextBytes(databaseKey);
                    write(keyFile, encryptLegacy("database-key", databaseKey));
                }
                recordKey = deriveRecordKey(databaseKey);
                final AtomicFile completion = completion(context);
                legacyMigration = !exists(completion);
                datacenterMigration = false;
                privateFileMigration = true;
                ready = false;
                if (!legacyMigration) {
                    final byte[] state = decrypt("profile-ready", read(completion));
                    if (Arrays.equals(state, READY_V4)) { ready = true; privateFileMigration = false; }
                    else if (Arrays.equals(state, READY_V3)) ready = false;
                    else if (Arrays.equals(state, READY_V2)) ready = false;
                    else if (Arrays.equals(state, MAGIC)) datacenterMigration = true;
                    else throw new LockedException();
                }
                initialized = true;
                if (UnigramEncryptionMode.isDisabling()) {
                    UnigramEncryptionMode.authorizeDisable(context);
                    legacyMigration = true;
                    privateFileMigration = true;
                    ready = false;
                } else if (UnigramEncryptionMode.isEnabling()) {
                    legacyMigration = true;
                    privateFileMigration = true;
                    ready = false;
                }
                return true;
            } catch (Exception e) {
                initialized = false;
                master = null;
                recordKey = null;
                if (databaseKey != null) Arrays.fill(databaseKey, (byte) 0);
                databaseKey = null;
                fail("initialize", e);
                return false;
            }
        }
    }

    public static boolean isLocked() { return locked; }
    public static boolean isReady() { return initialized && ready && !locked; }
    public static boolean isPreparing() { return preparing; }
    public static boolean isEncryptionEnabled() { return UnigramEncryptionMode.isEnabled(); }
    public static boolean canMigrate() { return legacyMigration && !locked; }
    public static boolean canMigratePrivateFiles() { return privateFileMigration && !locked; }
    public static String progress() { return progress; }

    public static void requireAvailable() {
        if (locked || (!initialized && !initialize(ApplicationLoader.applicationContext))) {
            throw new LockedException();
        }
    }

    public static void requireReady() {
        requireAvailable();
        if (!isReady()) throw new LockedException();
    }

    /** Account startup can discover a storage failure after the initial ready check. */
    public static boolean startApplication() {
        if (!isReady()) return false;
        try {
            ApplicationLoader.postInitApplication();
            return isReady();
        } catch (LockedException e) {
            fail("application-start", e);
            return false;
        }
    }

    public static void showGate(android.app.Activity activity) {
        final android.content.Intent original = new android.content.Intent(activity.getIntent())
                .setClass(activity, activity.getClass());
        final android.content.Intent gate = new android.content.Intent(activity, UnigramProfileActivity.class)
                .putExtra("unigram_resume", original)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
        gate.setData(original.getData());
        gate.setClipData(original.getClipData());
        gate.addFlags(original.getFlags() & (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        activity.startActivity(gate);
    }

    private static AtomicFile completion(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "unigram-profile-ready.bin"));
    }

    public static synchronized void prepareAsync(Context context) {
        if (preparing || isReady() || locked) return;
        preparing = true;
        new Thread(() -> {
            try {
                org.telegram.messenger.AndroidUtilities.getHelloWorld();
                org.telegram.messenger.NativeLoader.initNativeLibs(context);
                UnigramEncryptedPreferences.migrateContainers(context);
                migratePreferences(context);
                migrateFiles(context.getFilesDir());
                UnigramEncryptedMedia.migrateKeys(context.getCacheDir());
                if (UnigramEncryptionMode.isDisabling()) {
                    UnigramEncryptionMode.commitDisabled(context);
                    completion(context).delete();
                    new AtomicFile(new File(context.getFilesDir(), "unigram-device-profile.key")).delete();
                    if (exists(completion(context)) || exists(new AtomicFile(
                            new File(context.getFilesDir(), "unigram-device-profile.key")))) throw new IOException();
                    recordKey = null;
                    master = null;
                    Arrays.fill(databaseKey, (byte) 0);
                    databaseKey = null;
                    UnigramEncryptionMode.complete(context);
                } else {
                    write(completion(context), seal("profile-ready", READY_V4));
                    UnigramEncryptionMode.complete(context);
                }
                legacyMigration = false;
                datacenterMigration = false;
                privateFileMigration = false;
                ready = true;
            } catch (Exception | LinkageError e) {
                fail("migration", e);
            } finally { preparing = false; }
        }, "unigram-profile-migration").start();
    }

    private static void migratePreferences(Context context) throws IOException {
        progress = isEncryptionEnabled() ? "Шифрование настроек и данных аккаунтов…" : "Отключение шифрования настроек…";
        final File directory = new File(context.getApplicationInfo().dataDir, "shared_prefs");
        final File[] files = directory.listFiles();
        if (files == null) {
            if (directory.exists()) throw new IOException();
            return;
        }
        final java.util.Set<String> names = new java.util.HashSet<>();
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(".bak")) name = name.substring(0, name.length() - 4);
            if (name.endsWith(".xml")) names.add(name.substring(0, name.length() - 4));
        }
        for (String name : names) {
            if (!context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().commit()) {
                throw new LockedException();
            }
        }
    }

    private static void migrateFiles(File directory) throws Exception {
        UnigramProfileFiles.migrate(directory);
        final File[] files = directory.listFiles();
        if (files == null) throw new IOException();
        final java.util.Set<String> configs = new java.util.HashSet<>();
        for (File file : files) {
            if (file.isDirectory() && (file.getName().startsWith("account")
                    || file.getName().equals("wallpaper")
                    || file.getName().startsWith("recover_database_"))) {
                migrateFiles(file);
            } else if (configName(file.getName()) != null) {
                configs.add(new File(directory, configName(file.getName())).getPath());
            } else if (file.getName().endsWith(".db")) {
                progress = isEncryptionEnabled() ? "Шифрование базы переписки… Не закрывайте Unigram." : "Перенос базы переписки… Не закрывайте Unigram.";
                final org.telegram.SQLite.SQLiteDatabase database =
                        new org.telegram.SQLite.SQLiteDatabase(file.getPath());
                database.close();
            }
        }
        progress = "Защита ключей авторизации…";
        for (String config : configs) {
            final byte[] data = readConfig(config);
            if (data != null) Arrays.fill(data, (byte) 0);
        }
    }

    /** Called from JNI. The SQLCipher data key exists in RAM only while the app runs. */
    public static byte[] databaseKey() {
        requireAvailable();
        return databaseKey == null ? new byte[0] : databaseKey.clone();
    }

    public static void fail() { locked = true; ready = false; }

    public static void fail(String operation, Throwable cause) {
        fail();
        logFailure(operation, cause);
    }

    static void logFailure(String operation, Throwable cause) {
        // Exception messages can contain plaintext preference values. Log types only,
        // without depending on FileLog or encrypted preferences during a storage fault.
        final StringBuilder types = new StringBuilder(operation);
        for (int i = 0; cause != null && i < 4; ++i, cause = cause.getCause()) {
            types.append(i == 0 ? ": " : " <- ").append(cause.getClass().getName());
        }
        android.util.Log.e("UnigramDeviceProfile", types.toString());
    }

    public static byte[] seal(String purpose, byte[] plaintext) {
        requireAvailable();
        if (!isEncryptionEnabled()) return plaintext.clone();
        try { return encrypt(purpose, plaintext); }
        catch (Exception e) { fail("encrypt", e); throw new LockedException(); }
    }

    public static byte[] open(String purpose, byte[] blob) {
        requireAvailable();
        if (!isProtected(blob) && !isEncryptionEnabled()) return blob.clone();
        try { return decrypt(purpose, blob); }
        catch (Exception e) { fail("decrypt", e); throw new LockedException(); }
    }

    public static byte[] openCacheRecord(String purpose, byte[] blob) throws IOException {
        requireAvailable();
        if (!isProtected(blob) && !isEncryptionEnabled()) return blob.clone();
        try { return decrypt(purpose, blob); }
        catch (Exception e) { throw new IOException("Invalid encrypted cache record", e); }
    }

    public static byte[] sealFile(String purpose, byte[] plaintext) {
        requireAvailable();
        if (!isEncryptionEnabled()) return plaintext.clone();
        try { return encrypt(purpose, plaintext, UnigramProfileFiles.MAX_BYTES); }
        catch (Exception e) { fail("private-file-encrypt", e); throw new LockedException(); }
    }

    public static byte[] openFile(String purpose, byte[] blob) {
        requireAvailable();
        if (!isProtected(blob) && !isEncryptionEnabled()) return blob.clone();
        try { return decryptRecord(purpose, blob, RECORD_V2, recordKey, 2, UnigramProfileFiles.MAX_BYTES); }
        catch (Exception e) { fail("private-file-decrypt", e); throw new LockedException(); }
    }

    @TargetApi(Build.VERSION_CODES.M)
    private static SecretKey generateMaster(Context context) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                && context.getPackageManager()
                .hasSystemFeature("android.hardware.strongbox_keystore")) {
            try { return generate(true); }
            catch (java.security.ProviderException ignored) { }
        }
        return generate(false);
    }

    @TargetApi(Build.VERSION_CODES.M)
    private static SecretKey generate(boolean strongBox) throws Exception {
        final KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).setUserAuthenticationRequired(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) spec.setIsStrongBoxBacked(strongBox);
        final KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(spec.build());
        return generator.generateKey();
    }

    /** Domain-separated data key; only its Keystore-wrapped random root is persisted. */
    private static SecretKey deriveRecordKey(byte[] root) throws Exception {
        final Mac derivation = Mac.getInstance("HmacSHA256");
        derivation.init(new SecretKeySpec(root, "HmacSHA256"));
        final byte[] bytes = derivation.doFinal(
                "unigram-profile-record-key-v2".getBytes(StandardCharsets.UTF_8));
        try { return new SecretKeySpec(bytes, "AES"); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    private static byte[] encrypt(String purpose, byte[] plaintext) throws Exception {
        return encrypt(purpose, plaintext, MAX_FILE_BYTES);
    }

    private static byte[] encrypt(String purpose, byte[] plaintext, int maximum) throws Exception {
        if (plaintext.length > maximum) throw new IOException();
        final byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        // Each call owns its cipher; ordinary writes never enter Keystore or LOCK.
        final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, recordKey, new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad(2, purpose));
        final byte[] encrypted = cipher.doFinal(plaintext);
        return ByteBuffer.allocate(RECORD_V2.length + IV_BYTES + encrypted.length)
                .put(RECORD_V2).put(iv).put(encrypted).array();
    }

    private static byte[] encryptLegacy(String purpose, byte[] plaintext) throws Exception {
        if (plaintext.length > MAX_FILE_BYTES) throw new IOException();
        final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, master);
        cipher.updateAAD(aad(1, purpose));
        final byte[] encrypted = cipher.doFinal(plaintext);
        final byte[] iv = cipher.getIV();
        if (iv.length != IV_BYTES) throw new IOException();
        return ByteBuffer.allocate(MAGIC.length + IV_BYTES + encrypted.length)
                .put(MAGIC).put(iv).put(encrypted).array();
    }

    private static byte[] decrypt(String purpose, byte[] blob) throws Exception {
        if (isLegacyRecord(blob)) {
            // Read old records once during upgrade, keeping hardware calls serialized.
            // In-memory reads and new-format writes do not acquire this monitor.
            synchronized (LOCK) { return decryptLegacy(purpose, blob); }
        }
        return decryptRecord(purpose, blob, RECORD_V2, recordKey, 2);
    }

    private static byte[] decryptLegacy(String purpose, byte[] blob) throws Exception {
        return decryptRecord(purpose, blob, MAGIC, master, 1);
    }

    private static byte[] decryptRecord(String purpose, byte[] blob, byte[] format,
                                      SecretKey key, int version) throws Exception {
        return decryptRecord(purpose, blob, format, key, version, MAX_FILE_BYTES);
    }

    private static byte[] decryptRecord(String purpose, byte[] blob, byte[] format,
                                      SecretKey key, int version, int maximum) throws Exception {
        if (!hasMagic(blob, format) || blob.length < format.length + IV_BYTES + TAG_BYTES
                || blob.length > maximum + format.length + IV_BYTES + TAG_BYTES) {
            throw new IOException();
        }
        final byte[] iv = Arrays.copyOfRange(blob, format.length, format.length + IV_BYTES);
        final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad(version, purpose));
        return cipher.doFinal(blob, format.length + IV_BYTES, blob.length - format.length - IV_BYTES);
    }

    private static byte[] aad(int version, String purpose) {
        return ("unigram-profile-v" + version + ":" + purpose).getBytes(StandardCharsets.UTF_8);
    }

    public static boolean isProtected(byte[] bytes) {
        return hasMagic(bytes, MAGIC) || hasMagic(bytes, RECORD_V2);
    }

    public static boolean isLegacyRecord(byte[] bytes) { return hasMagic(bytes, MAGIC); }

    private static boolean hasMagic(byte[] bytes, byte[] format) {
        if (bytes.length < format.length) return false;
        for (int i = 0; i < format.length; ++i) if (bytes[i] != format[i]) return false;
        return true;
    }

    private static boolean isDatacenterConfig(String name) {
        return DATACENTER_CONFIG.matcher(name).matches();
    }

    private static String configName(String name) {
        if (name.endsWith(".bak")) name = name.substring(0, name.length() - 4);
        return name.equals("tgnet.dat") || name.equals("tgnet_engine.dat") || isDatacenterConfig(name) ? name : null;
    }

    private static boolean hasProtectedFiles(File directory) throws IOException {
        return hasProtectedFiles(directory, directory);
    }

    private static void rejectUnsupportedProfile(Context context) throws IOException {
        for (File directory : new File[]{context.getFilesDir(), context.getNoBackupFilesDir()}) {
            final File[] files = directory.listFiles();
            if (files == null) throw new IOException();
            for (File file : files) {
                String name = file.getName();
                if (name.endsWith(".bak") || name.endsWith(".new")) name = name.substring(0, name.length() - 4);
                if ((name.endsWith("-device-profile.key") && !name.equals("unigram-device-profile.key"))
                        || (name.endsWith("-profile-prefs") && !name.equals("unigram-profile-prefs"))) {
                    throw new LockedException();
                }
            }
        }
    }

    private static boolean hasProtectedFiles(File directory, File root) throws IOException {
        final File[] files = directory.listFiles();
        if (files == null) throw new IOException();
        for (File file : files) {
            final String name = file.getName();
            final String candidate = name.endsWith(".new")
                    ? name.substring(0, name.length() - 4) : name;
            if (file.isDirectory() && (file.getName().startsWith("account")
                    || file.getName().equals("wallpaper")
                    || file.getName().startsWith("recover_database_"))) {
                if (hasProtectedFiles(file, root)) return true;
            } else if (configName(candidate) != null || UnigramProfileFiles.isPrivate(new File(directory, candidate), root)) {
                try (FileInputStream stream = new FileInputStream(file)) {
                    final byte[] header = new byte[MAGIC.length];
                    if (stream.read(header) == header.length) {
                        if (isProtected(header)) return true;
                        if (header[2] == 'P' && header[3] == 'F'
                                && header[4] == 0 && header[5] == 0 && header[6] == 0
                                && (header[7] == 1 || header[7] == 2)) throw new LockedException();
                    }
                }
            } else if (file.getName().endsWith(".db") && file.length() > 0) {
                try (FileInputStream stream = new FileInputStream(file)) {
                    final byte[] header = new byte[16];
                    if (stream.read(header) != header.length
                            || !Arrays.equals(header, "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static boolean exists(AtomicFile file) {
        return file.getBaseFile().exists()
                || new File(file.getBaseFile().getPath() + ".bak").exists();
    }

    public static byte[] read(AtomicFile file) throws IOException {
        try (FileInputStream stream = file.openRead();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            final byte[] buffer = new byte[8192];
            int length;
            while ((length = stream.read(buffer)) != -1) {
                if (output.size() + length > MAX_FILE_BYTES + 128) throw new IOException();
                output.write(buffer, 0, length);
            }
            return output.toByteArray();
        }
    }

    public static void write(AtomicFile file, byte[] blob) throws IOException {
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            // New Android versions write to AtomicFile's .new file first.
            // Set permissions on the descriptor, including the first write.
            try { android.system.Os.fchmod(output.getFD(), 0600); }
            catch (android.system.ErrnoException e) { throw new IOException(e); }
            output.write(blob);
            file.finishWrite(output);
        } catch (IOException | RuntimeException e) {
            if (output != null) file.failWrite(output);
            throw e;
        }
    }

    private static String configPurpose(String path) throws IOException {
        final File root = ApplicationLoader.applicationContext.getFilesDir().getCanonicalFile();
        final File file = new File(path).getCanonicalFile();
        final String prefix = root.getPath() + File.separator;
        if (!file.getPath().startsWith(prefix) || configName(file.getName()) == null
                || file.getName().endsWith(".bak")) {
            throw new IOException();
        }
        return "config:" + file.getPath().substring(prefix.length());
    }

    /** Called from JNI, before a network thread starts. Migrates plaintext exactly once. */
    public static byte[] readConfig(String path) {
        requireAvailable();
        byte[] blob = null;
        try {
            final String purpose = configPurpose(path);
            final AtomicFile file = new AtomicFile(new File(path));
            if (!exists(file)) return null;
            blob = read(file);
            if (isProtected(blob)) {
                final byte[] data = open(purpose, blob);
                try {
                    if (!isEncryptionEnabled()) writeConfig(path, data.clone());
                    else if (isLegacyRecord(blob)) write(file, seal(purpose, data));
                    return data;
                } catch (Exception e) { Arrays.fill(data, (byte) 0); throw e; }
            }
            // V1 already protected sessions and databases, but missed dc*conf.dat.
            // Upgrading its marker permits only those omitted files to be imported.
            if (!canMigrate() && !(datacenterMigration
                    && isDatacenterConfig(file.getBaseFile().getName()))) throw new IOException();
            if (blob.length < 4) throw new IOException();
            final int size = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (size <= 0 || size != blob.length - 4) throw new IOException();
            final byte[] data = Arrays.copyOfRange(blob, 4, blob.length);
            try { if (isEncryptionEnabled()) write(file, seal(purpose, data)); }
            catch (Exception e) { Arrays.fill(data, (byte) 0); throw e; }
            return data;
        } catch (Exception e) {
            fail("config-read", e);
            throw new LockedException();
        } finally { if (blob != null) Arrays.fill(blob, (byte) 0); }
    }

    public static void writeConfig(String path, byte[] data) {
        requireAvailable();
        try {
            final String purpose = configPurpose(path);
            final byte[] blob = isEncryptionEnabled() ? seal(purpose, data)
                    : ByteBuffer.allocate(4 + data.length).order(ByteOrder.LITTLE_ENDIAN).putInt(data.length).put(data).array();
            write(new AtomicFile(new File(path)), blob);
        }
        catch (Exception e) { fail("config-write", e); throw new LockedException(); }
        finally { Arrays.fill(data, (byte) 0); }
    }
}
