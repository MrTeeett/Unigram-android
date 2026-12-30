package org.unigram.android.security;

import android.content.Context;
import com.sun.net.httpserver.HttpServer;
import okhttp3.*;
import org.unigram.android.translation.donor.utils.HttpClient;
import org.unigram.android.translation.donor.utils.SecureEndpoint;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.secretmedia.EncryptedFileInputStream;

import java.io.*;
import java.lang.reflect.Field;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.spec.SecretKeySpec;

public final class EncryptionBoundaryTest {
    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
    }
    private static void field(String name, Object value) throws Exception {
        Field field = UnigramDeviceProfile.class.getDeclaredField(name);
        field.setAccessible(true); field.set(null, value);
    }
    private static void reject(Throwing action, String name) throws Exception {
        try { action.run(); } catch (IOException | SecurityException expected) { field("locked", false); return; }
        catch (java.util.concurrent.ExecutionException expected) {
            if (!(expected.getCause() instanceof IOException) && !(expected.getCause() instanceof SecurityException)) throw expected;
            field("locked", false); return;
        }
        throw new AssertionError(name);
    }
    private interface Throwing { void run() throws Exception; }

    private static void profileFiles() throws Exception {
        File root = ApplicationLoader.applicationContext.getFilesDir();
        File theme = new File(root, "custom.attheme");
        byte[] original = "fixture theme\nWPS\nfixture private wallpaper\nWPE\n".getBytes("UTF-8");
        Files.write(theme.toPath(), original);
        field("privateFileMigration", true);
        UnigramProfileFiles.migrate(root);
        field("privateFileMigration", false);
        check(UnigramDeviceProfile.isProtected(Files.readAllBytes(theme.toPath())), "legacy private file migrated");
        try (UnigramProfileFiles.Input input = UnigramProfileFiles.input(theme)) {
            check(input.length() == original.length, "upload uses plaintext length");
            input.position(14);
            check(input.read() == (original[14] & 255), "theme parser can seek in authenticated plaintext");
            input.seek(0);
            check(Arrays.equals(input.readAllBytes(), original), "legitimate theme preserved");
        }
        File renamed = new File(root, "renamed.attheme");
        Files.copy(theme.toPath(), renamed.toPath());
        reject(() -> UnigramProfileFiles.input(renamed), "ciphertext swap between file identities rejected");
        renamed.delete();
        byte[] damaged = Files.readAllBytes(theme.toPath()); damaged[damaged.length - 1] ^= 1;
        Files.write(renamed.toPath(), damaged);
        reject(() -> UnigramProfileFiles.input(renamed), "GCM tag corruption rejected");
        Files.write(renamed.toPath(), original);
        reject(() -> UnigramProfileFiles.input(renamed), "post-migration plaintext downgrade rejected");
        renamed.delete();
        byte[] large = new byte[17 * 1024 * 1024]; new Random(17).nextBytes(large);
        File wallpaper = new File(root, "custom_wp_original.jpg");
        try (OutputStream output = UnigramProfileFiles.output(wallpaper)) { output.write(large); }
        try (InputStream input = UnigramProfileFiles.input(wallpaper)) {
            check(Arrays.equals(input.readAllBytes(), large), "large wallpaper supported beyond root-record limit");
        }
        File exported = new File(root.getParentFile(), "shared.attheme");
        try (InputStream input = UnigramProfileFiles.input(theme); OutputStream output = UnigramProfileFiles.output(exported)) {
            input.transferTo(output);
        }
        check(Arrays.equals(Files.readAllBytes(exported.toPath()), original), "explicit export preserves ordinary format");
    }

    private static void media() throws Exception {
        File file = new File(ApplicationLoader.applicationContext.getCacheDir(), "fixture.ogg.enc");
        File key = UnigramEncryptedMedia.keyFile(file);
        byte[] original = new byte[200000]; new Random(7).nextBytes(original);
        byte[] ciphertext = original.clone();
        UnigramEncryptedMedia.Writer writer = new UnigramEncryptedMedia.Writer();
        Utilities.aesCtrDecryptionByteArray(ciphertext, writer.key, writer.iv.clone(), 0, ciphertext.length, 0);
        writer.add(ByteBuffer.wrap(ciphertext, 0, 32768), 0);
        writer.add(ByteBuffer.wrap(ciphertext, 32768, ciphertext.length - 32768), 32768);
        Files.write(file.toPath(), ciphertext);
        writer.finish(key);
        check(UnigramDeviceProfile.isProtected(Files.readAllBytes(key.toPath())), "media key is device wrapped");
        check(UnigramEncryptedMedia.ready(file), "complete encrypted media accepted");
        byte[] sidecar = Files.readAllBytes(key.toPath());
        byte[] alteredSidecar = sidecar.clone(); alteredSidecar[alteredSidecar.length - 1] ^= 1;
        Files.write(key.toPath(), alteredSidecar);
        check(!UnigramEncryptedMedia.ready(file) && !UnigramDeviceProfile.isLocked(), "invalid cache key is a miss without locking the profile");
        Files.write(key.toPath(), sidecar);
        try (UnigramEncryptedMedia.Reader input = new UnigramEncryptedMedia.Reader(file, key)) {
            byte[] result = new byte[65539];
            check(input.readAt(65533, result, 0, result.length) == result.length, "random reads cross authentication blocks");
            check(Arrays.equals(result, Arrays.copyOfRange(original, 65533, 65533 + result.length)), "authenticated media content preserved");
        }
        try (EncryptedFileInputStream input = new EncryptedFileInputStream(file, key)) {
            check(input.read() == (original[0] & 255), "single-byte stream read decrypts");
            check(input.skip(65532) == 65532, "seek stream to next block");
            check(input.read() == (original[65533] & 255), "stream seek preserves CTR offset");
        }
        byte[] buffer = ciphertext.clone(); UnigramEncryptedMedia.decryptBuffer(buffer, 0, buffer.length, key);
        check(Arrays.equals(buffer, original), "thumbnail decode verifies all blocks");
        ciphertext[70000] ^= 1; Files.write(file.toPath(), ciphertext);
        reject(() -> {
            try (UnigramEncryptedMedia.Reader input = new UnigramEncryptedMedia.Reader(file, key)) {
                input.readAt(65536, new byte[1], 0, 1);
            }
        }, "changed ciphertext rejected before decode");
        reject(() -> UnigramEncryptedMedia.decryptBuffer(ciphertext, 0, ciphertext.length, key), "thumbnail tampering rejected");
        Files.write(file.toPath(), Arrays.copyOf(ciphertext, ciphertext.length - 1));
        reject(() -> new UnigramEncryptedMedia.Reader(file, key), "truncated payload rejected");
        UnigramEncryptedMedia.Writer resumed = new UnigramEncryptedMedia.Writer();
        check(!Arrays.equals(resumed.key, writer.key) && !Arrays.equals(resumed.iv, writer.iv), "incomplete transfer restarts with a fresh CTR stream");
        reject(() -> resumed.add(ByteBuffer.wrap(new byte[16]), 16), "noncontiguous CTR write rejected");
        File legacy = new File(file.getParentFile(), "old.enc.key"); Files.write(legacy.toPath(), new byte[48]);
        UnigramEncryptedMedia.removeLegacyKeys();
        check(!legacy.exists() && key.exists(), "plaintext legacy sidecars removed; wrapped sidecars retained");
    }

    private static void network() throws Exception {
        for (String url : new String[]{"https://api.example.com/v1", "http://127.0.0.1:8080/v1", "http://[::1]/v1"}) {
            check(SecureEndpoint.isAllowed(HttpUrl.get(url)), "secure endpoint allowed: " + url);
        }
        for (String url : new String[]{"http://example.com", "http://localhost", "http://192.168.1.2", "http://127.0.0.1.example.com", "http://127.0.0.1@evil.example", "http://2130706433"}) {
            check(!SecureEndpoint.isAllowed(HttpUrl.get(url)), "cleartext alias rejected: " + url);
        }
        AtomicInteger delivered = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/ok", exchange -> { delivered.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "http://remote.invalid:" + port + "/ok");
            exchange.sendResponseHeaders(302, -1); exchange.close();
        });
        server.start();
        try {
            OkHttpClient client = HttpClient.INSTANCE.getInstance().newBuilder()
                    .dns(host -> Collections.singletonList(InetAddress.getByName("127.0.0.1"))).build();
            try (Response response = client.newCall(new Request.Builder().url("http://127.0.0.1:" + port + "/ok").build()).execute()) {
                check(response.code() == 200, "local AI HTTP still works");
            }
            reject(() -> client.newCall(new Request.Builder().url("http://remote.invalid:" + port + "/ok")
                    .header("Authorization", "Bearer fixture-only").build()).execute(), "remote HTTP rejected at send boundary");
            reject(() -> client.newCall(new Request.Builder().url("http://127.0.0.1:" + port + "/redirect")
                    .header("Authorization", "Bearer fixture-only").build()).execute(), "redirect to remote HTTP rejected before headers");
            OkHttpClient proxied = client.newBuilder().proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port))).build();
            reject(() -> proxied.newCall(new Request.Builder().url("http://127.0.0.1:" + port + "/ok").build()).execute(), "loopback credentials cannot reach a proxy");
            check(delivered.get() == 1, "rejected requests delivered no text or credentials");
        } finally { server.stop(0); }
    }

    public static void main(String[] args) throws Exception {
        ApplicationLoader.applicationContext = new Context(new File(args[0]));
        profileNamespace();
        field("recordKey", new SecretKeySpec(new byte[32], "AES"));
        field("initialized", true); field("locked", false);
        try {
            profileFiles(); media(); network(); preferenceNames(); optionalMode();
            System.out.println("Android private files, legacy preferences, media integrity, restart and HTTP boundaries passed");
        } finally {
            Field writer = UnigramEncryptedPreferences.class.getDeclaredField("WRITER");
            writer.setAccessible(true);
            ((java.util.concurrent.ExecutorService) writer.get(null)).shutdownNow();
        }
    }

    private static void profileNamespace() throws Exception {
        Context context = ApplicationLoader.applicationContext;
        java.lang.reflect.Method guard = UnigramDeviceProfile.class.getDeclaredMethod("rejectUnsupportedProfile", Context.class);
        guard.setAccessible(true);
        guard.invoke(null, context);
        byte[] original = "old test profile key identity".getBytes("UTF-8");
        for (String suffix : new String[]{"", ".bak", ".new"}) {
            File old = new File(context.getFilesDir(), "nx-device-profile.key" + suffix);
            Files.write(old.toPath(), original);
            try {
                guard.invoke(null, context);
                throw new AssertionError("old protected test profile must require a deliberate reset");
            } catch (java.lang.reflect.InvocationTargetException e) {
                check(e.getCause() instanceof UnigramDeviceProfile.LockedException, "old marker fails closed");
            }
            check(Arrays.equals(Files.readAllBytes(old.toPath()), original)
                    && !new File(context.getFilesDir(), "unigram-device-profile.key").exists(),
                    "old marker is preserved without creating a new key");
            Files.delete(old.toPath());
        }
        for (String configName : new String[] {"tgnet.dat", "tgnet_engine.dat"}) {
            File config = new File(context.getFilesDir(), configName);
            byte[] oldRecord = {'N', 'X', 'P', 'F', 0, 0, 0, 2};
            Files.write(config.toPath(), oldRecord);
            java.lang.reflect.Method probe = UnigramDeviceProfile.class.getDeclaredMethod("hasProtectedFiles", File.class);
            probe.setAccessible(true);
            try {
                probe.invoke(null, context.getFilesDir());
                throw new AssertionError("old ciphertext without a key marker must not become plaintext");
            } catch (java.lang.reflect.InvocationTargetException e) {
                check(e.getCause() instanceof UnigramDeviceProfile.LockedException, "old ciphertext fails closed");
            }
            check(Arrays.equals(Files.readAllBytes(config.toPath()), oldRecord), "old session ciphertext is unchanged");
            Files.delete(config.toPath());
        }
        guard.invoke(null, context);
    }

    private static File preferenceFile(File directory, String name, String suffix) throws Exception {
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(name.getBytes("UTF-8"));
        StringBuilder encoded = new StringBuilder();
        for (byte value : hash) encoded.append(String.format(Locale.ROOT, "%02x", value & 255));
        return new File(directory, encoded + suffix);
    }

    private static void preferenceNames() throws Exception {
        File testRoot = new File(ApplicationLoader.applicationContext.getFilesDir().getParentFile(), "preference-names");
        Context context = new Context(testRoot);
        ApplicationLoader.applicationContext = context;
        UnigramEncryptionMode.load(context, true);
        field("ready", true);
        File directory = new File(context.getNoBackupFilesDir(), "unigram-profile-prefs");
        check(directory.mkdirs(), "test preference directory created");
        String[] names = {"FirebaseAppHeartBeat", "FirebaseAppHeartBeatStorage", "_GRECAPTCHA",
                "WebViewChromiumPrefs", "WebViewProfilePrefsDefault", context.getPackageName() + "_preferences"};
        Map<File, byte[]> originals = new HashMap<>();
        for (String name : names) {
            byte[] data = UnigramDeviceProfile.seal("preferences:" + name, "{\"retained\":[\"s\",\"value\"]}".getBytes("UTF-8"));
            File file = preferenceFile(directory, name, ".bin");
            Files.write(file.toPath(), data); originals.put(file, data);
        }
        File unrelated = new File(directory, "other-application.bin");
        byte[] outsideData = "unrelated application data".getBytes("UTF-8");
        Files.write(unrelated.toPath(), outsideData);
        UnigramEncryptionMode.requestChange(context, false);
        for (String name : names) {
            check(new String(Files.readAllBytes(preferenceFile(directory, name, ".name").toPath()), "UTF-8").equals(name),
                    "legacy SDK preference namespace recovered: " + name);
        }
        for (Map.Entry<File, byte[]> original : originals.entrySet()) {
            check(Arrays.equals(Files.readAllBytes(original.getKey().toPath()), original.getValue()),
                    "preparation leaves encrypted settings unchanged");
        }
        check(Arrays.equals(Files.readAllBytes(unrelated.toPath()), outsideData), "unrelated .bin preserved byte for byte");
        File pending = new File(context.getNoBackupFilesDir(), "unigram-encryption-pending");
        check(Arrays.equals(UnigramDeviceProfile.open("encryption-mode", Files.readAllBytes(pending.toPath())), "disable".getBytes("UTF-8")),
                "complete legacy namespace plan permits an authenticated disable request");
        Files.delete(pending.toPath());
        for (String name : names) Files.delete(preferenceFile(directory, name, ".name").toPath());

        File foreign = preferenceFile(directory, "org.other.application_preferences", ".bin");
        Files.write(foreign.toPath(), outsideData);
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "unknown namespace blocks switching before conversion");
        check(!pending.exists() && Arrays.equals(Files.readAllBytes(foreign.toPath()), outsideData), "unknown data and current mode preserved");
        for (String name : names) check(!preferenceFile(directory, name, ".name").exists(), "incomplete plan writes no partial metadata");
        Files.delete(foreign.toPath());

        File outside = new File(testRoot.getParentFile(), "another-application.dat");
        Files.write(outside.toPath(), outsideData);
        File index = preferenceFile(directory, names[0], ".name");
        Files.createSymbolicLink(index.toPath(), outside.toPath());
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "metadata symlink cannot overwrite external data");
        check(Arrays.equals(Files.readAllBytes(outside.toPath()), outsideData) && !pending.exists(), "external symlink target preserved");
        Files.delete(index.toPath());
        File backup = preferenceFile(directory, names[0], ".bin.bak");
        Files.createSymbolicLink(backup.toPath(), outside.toPath());
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "AtomicFile backup symlink is rejected before recovery");
        check(Arrays.equals(Files.readAllBytes(outside.toPath()), outsideData), "external backup target preserved");
        Files.delete(backup.toPath());

        File protectedFile = preferenceFile(directory, names[0], ".bin");
        byte[] committed = Files.readAllBytes(protectedFile.toPath());
        Files.write(backup.toPath(), outsideData);
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "foreign backup cannot replace authenticated settings");
        check(Arrays.equals(Files.readAllBytes(protectedFile.toPath()), committed)
                        && Arrays.equals(Files.readAllBytes(backup.toPath()), outsideData) && !pending.exists(),
                "failed backup validation preserves both original files and encryption mode");
        Files.delete(backup.toPath());

        Files.write(backup.toPath(), committed);
        Files.write(protectedFile.toPath(), outsideData);
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "a valid backup cannot overwrite an unrelated base file");
        check(Arrays.equals(Files.readAllBytes(protectedFile.toPath()), outsideData)
                        && Arrays.equals(Files.readAllBytes(backup.toPath()), committed), "both base and backup are preserved");
        Files.delete(backup.toPath());
        Files.write(protectedFile.toPath(), committed);

        File uncommitted = preferenceFile(directory, names[0], ".bin.new");
        Files.write(uncommitted.toPath(), outsideData);
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "foreign temporary payload cannot be truncated by AtomicFile");
        check(Arrays.equals(Files.readAllBytes(uncommitted.toPath()), outsideData)
                        && Arrays.equals(Files.readAllBytes(protectedFile.toPath()), committed) && !pending.exists(),
                "unknown temporary data, committed settings and mode are preserved");
        Files.delete(uncommitted.toPath());

        File indexNew = preferenceFile(directory, names[0], ".name.new");
        File absentTarget = new File(testRoot.getParentFile(), "unrelated-new-file.dat");
        Files.createSymbolicLink(indexNew.toPath(), absentTarget.toPath());
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "dangling temporary symlink cannot create files outside Unigram");
        check(Files.isSymbolicLink(indexNew.toPath()) && !absentTarget.exists() && !pending.exists(),
                "dangling link and absent external target remain unchanged");
        Files.delete(indexNew.toPath());

        Files.write(indexNew.toPath(), outsideData);
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "foreign temporary metadata cannot be truncated by namespace recovery");
        check(Arrays.equals(Files.readAllBytes(indexNew.toPath()), outsideData) && !pending.exists()
                        && !index.exists(), "unvalidated temporary metadata is preserved before all writes");
        Files.delete(indexNew.toPath());

        field("ready", true);
        byte[] staged = UnigramDeviceProfile.seal("preferences:" + names[0], "{\"staged\":[\"b\",true]}".getBytes("UTF-8"));
        Files.write(uncommitted.toPath(), staged);
        Files.write(indexNew.toPath(), names[0].getBytes("UTF-8"));
        UnigramEncryptedPreferences.rememberLegacyNames(context);
        check(Arrays.equals(Files.readAllBytes(protectedFile.toPath()), committed)
                        && Arrays.equals(Files.readAllBytes(uncommitted.toPath()), staged) && !pending.exists(),
                "authenticated temporary data permits preparation without becoming committed data");
        Files.delete(uncommitted.toPath());

        Files.write(index.toPath(), "org.other.application_preferences".getBytes("UTF-8"));
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "mismatched index is preserved and cannot reassign a container");
        check(new String(Files.readAllBytes(index.toPath()), "UTF-8").equals("org.other.application_preferences"), "invalid metadata not overwritten");
        Files.delete(index.toPath());

        File indexBackup = preferenceFile(directory, names[0], ".name.bak");
        Files.write(index.toPath(), names[0].getBytes("UTF-8"));
        Files.write(indexBackup.toPath(), "org.other.application_preferences".getBytes("UTF-8"));
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "invalid index backup cannot replace committed metadata");
        check(new String(Files.readAllBytes(index.toPath()), "UTF-8").equals(names[0])
                        && new String(Files.readAllBytes(indexBackup.toPath()), "UTF-8").equals("org.other.application_preferences"),
                "index validation has no AtomicFile recovery side effects");
        Files.delete(indexBackup.toPath()); Files.delete(index.toPath());

        File moved = new File(context.getNoBackupFilesDir(), "another-directory");
        Files.move(directory.toPath(), moved.toPath());
        Files.createSymbolicLink(directory.toPath(), moved.toPath());
        reject(() -> { field("ready", true); UnigramEncryptionMode.requestChange(context, false); }, "directory alias cannot extend the migration scope");
        check(Arrays.equals(Files.readAllBytes(new File(moved, unrelated.getName()).toPath()), outsideData), "aliased directory data preserved");
        Files.delete(directory.toPath());
        Files.move(moved.toPath(), directory.toPath());
    }

    private static void optionalMode() throws Exception {
        Context context = new Context(new File(ApplicationLoader.applicationContext.getFilesDir().getParentFile(), "optional-mode"));
        ApplicationLoader.applicationContext = context;
        check(!UnigramEncryptionMode.load(context, false) && UnigramEncryptionMode.needsChoice(), "fresh installation requires an explicit choice");
        UnigramEncryptionMode.choose(context, false);
        check(UnigramEncryptionMode.load(context, false) && !UnigramEncryptionMode.isEnabled(), "disabled choice survives restart");
        check(!new File(context.getFilesDir(), "unigram-device-profile.key").exists(), "disabled choice creates no device key");
        File wallpaper = new File(context.getFilesDir(), "wallpaper.jpg");
        byte[] picture = "optional private wallpaper".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        UnigramProfileFiles.write(wallpaper, picture);
        check(Arrays.equals(Files.readAllBytes(wallpaper.toPath()), picture), "disabled private file is stored without encryption");
        java.lang.reflect.Method protectedFiles = UnigramDeviceProfile.class.getDeclaredMethod("hasProtectedFiles", File.class);
        protectedFiles.setAccessible(true);
        ApplicationLoader.applicationContext = null;
        try {
            check(!(boolean) protectedFiles.invoke(null, context.getFilesDir()),
                    "plaintext profile detection works before Application.onCreate and its static context");
        } finally { ApplicationLoader.applicationContext = context; }
        try (UnigramProfileFiles.Input input = UnigramProfileFiles.input(wallpaper)) {
            check(Arrays.equals(input.readAllBytes(), picture), "disabled private file remains readable");
        }
        File media = new File(context.getCacheDir(), "optional.enc");
        File mediaKey = UnigramEncryptedMedia.keyFile(media);
        byte[] ciphertext = picture.clone();
        UnigramEncryptedMedia.Writer writer = new UnigramEncryptedMedia.Writer();
        Utilities.aesCtrDecryptionByteArray(ciphertext, writer.key, writer.iv.clone(), 0, ciphertext.length, 0);
        writer.add(ByteBuffer.wrap(ciphertext), 0);
        Files.write(media.toPath(), ciphertext);
        writer.finish(mediaKey);
        check(!UnigramDeviceProfile.isProtected(Files.readAllBytes(mediaKey.toPath())) && UnigramEncryptedMedia.ready(media),
                "disabled media metadata requires no system key");
        reject(() -> UnigramEncryptionMode.load(context, true), "editing the mode cannot bypass an existing protected profile");
        File pending = new File(context.getNoBackupFilesDir(), "unigram-encryption-pending");
        UnigramDeviceProfile.write(new android.util.AtomicFile(pending), "enable".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        check(UnigramEncryptionMode.load(context, false) && UnigramEncryptionMode.isEnabled(), "enable request resumes before account startup");
        field("privateFileMigration", true);
        UnigramProfileFiles.migrate(context.getFilesDir());
        field("privateFileMigration", false);
        UnigramEncryptedMedia.migrateKeys(context.getCacheDir());
        check(UnigramDeviceProfile.isProtected(Files.readAllBytes(wallpaper.toPath())), "enable migrates existing plaintext wallpaper");
        check(UnigramDeviceProfile.isProtected(Files.readAllBytes(mediaKey.toPath())) && UnigramEncryptedMedia.ready(media),
                "enable wraps existing plaintext media metadata without losing media");
        UnigramEncryptionMode.complete(context);
        byte[] sealed = UnigramDeviceProfile.seal("encryption-mode", "disable".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] damaged = sealed.clone(); damaged[damaged.length - 1] ^= 1;
        UnigramDeviceProfile.write(new android.util.AtomicFile(pending), damaged);
        check(UnigramEncryptionMode.load(context, true) && UnigramEncryptionMode.isEnabled(), "pending disable starts with the original encrypted mode");
        reject(() -> UnigramEncryptionMode.authorizeDisable(context), "forged disable request cannot expose profile data");
        UnigramDeviceProfile.write(new android.util.AtomicFile(pending), sealed);
        UnigramEncryptionMode.load(context, true);
        UnigramEncryptionMode.authorizeDisable(context);
        check(!UnigramEncryptionMode.isEnabled(), "authenticated disable permits data conversion");
        UnigramProfileFiles.migrate(context.getFilesDir());
        UnigramEncryptedMedia.migrateKeys(context.getCacheDir());
        check(Arrays.equals(Files.readAllBytes(wallpaper.toPath()), picture) && UnigramEncryptedMedia.ready(media),
                "disable preserves wallpaper and cached media contents");
        UnigramEncryptionMode.commitDisabled(context);
        check(UnigramEncryptionMode.load(context, true) && UnigramEncryptionMode.isEnabled(), "interrupted disable still loads the original device key");
        UnigramEncryptionMode.authorizeDisable(context);
        UnigramEncryptionMode.complete(context);
        check(UnigramEncryptionMode.load(context, false) && !UnigramEncryptionMode.isEnabled(), "completed disable needs no protected profile or pending request");
    }
}
