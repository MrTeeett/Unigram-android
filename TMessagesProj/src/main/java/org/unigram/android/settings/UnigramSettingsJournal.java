package org.unigram.android.settings;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.Os;
import android.system.OsConstants;
import android.util.AtomicFile;

import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class UnigramSettingsJournal {
    private static final String ALIAS = "nx.settings-recovery.aes_gcm.v1";
    private static final byte[] MAGIC = {'N', 'X', 'J', 'R', 0, 0, 0, 1};
    private static final int MAX_BYTES = UnigramSettingsFile.MAX_PAYLOAD_BYTES + 36;
    private final File directory;
    private final AtomicFile pending;
    private final AtomicFile committed;

    UnigramSettingsJournal(Context context) throws IOException {
        directory = new File(context.getNoBackupFilesDir(), "nx-settings-import");
        rejectLink(directory.getParentFile());
        rejectLink(directory);
        if (!directory.getCanonicalFile().equals(directory.getAbsoluteFile())) throw unavailable();
        if (directory.exists() && !directory.isDirectory()) throw unavailable();
        pending = file("pending.bin");
        committed = file("committed.bin");
    }

    private AtomicFile file(String name) throws IOException {
        File base = new File(directory, name);
        for (String suffix : new String[]{"", ".bak", ".new"}) {
            File candidate = new File(base.getPath() + suffix);
            rejectLink(candidate);
            if (candidate.isDirectory()) throw unavailable();
        }
        return new AtomicFile(base);
    }

    private static void rejectLink(File file) throws IOException {
        try { Os.readlink(file.getPath()); throw unavailable(); }
        catch (android.system.ErrnoException e) {
            if (e.errno != OsConstants.ENOENT && e.errno != OsConstants.EINVAL) throw unavailable();
        }
    }

    private static boolean exists(AtomicFile file) {
        return file.getBaseFile().exists() || new File(file.getBaseFile().getPath() + ".bak").exists();
    }

    UnigramSettingsFile.Checkpoint read() throws IOException {
        if (!exists(pending)) {
            if (exists(committed)) throw unavailable();
            return null;
        }
        byte[] record = read(pending), plaintext = null, marker = null;
        try {
            if (exists(committed)) {
                byte[] encrypted = read(committed);
                try { marker = open(encrypted, "committed"); }
                finally { Arrays.fill(encrypted, (byte) 0); }
                if (marker.length != 32) throw unavailable();
                if (MessageDigest.isEqual(marker, digest(record))) return null;
            }
            plaintext = open(record, "pending");
            UnigramSettingsFile.Checkpoint checkpoint = UnigramSettingsFile.decodeCheckpoint(plaintext, UnigramSettingsSync.Platform.ANDROID);
            if (checkpoint.before.isEmpty()) throw unavailable();
            return checkpoint;
        } catch (RuntimeException e) { throw unavailable(); }
        finally {
            Arrays.fill(record, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
            if (marker != null) Arrays.fill(marker, (byte) 0);
        }
    }

    void checkpoint(UnigramSettingsFile.Checkpoint checkpoint) throws IOException {
        if (read() != null || checkpoint.before.isEmpty()) throw unavailable();
        if (!directory.isDirectory() && !directory.mkdirs()) throw unavailable();
        syncDirectory(directory.getParentFile());
        byte[] plaintext = UnigramSettingsFile.encodeCheckpoint(checkpoint, UnigramSettingsSync.Platform.ANDROID);
        byte[] record = null;
        try { record = seal(plaintext, "pending"); write(pending, record); }
        finally { Arrays.fill(plaintext, (byte) 0); if (record != null) Arrays.fill(record, (byte) 0); }
    }

    // Keep the authenticated rollback record through commit. Each subsequent
    // write first invalidates and syncs the commit marker, including a rollback
    // after an uncertain commit failure. A crash then sees either a complete
    // commit or the original checkpoint, never partially restored values with
    // an old marker claiming success.
    void prepareWrite() throws IOException {
        if (!exists(pending)) throw unavailable();
        byte[] marker = seal(new byte[32], "committed");
        try { write(committed, marker); }
        finally { Arrays.fill(marker, (byte) 0); }
    }

    void commit() throws IOException {
        byte[] record = read(pending), marker = null;
        try { marker = seal(digest(record), "committed"); write(committed, marker); }
        finally { Arrays.fill(record, (byte) 0); if (marker != null) Arrays.fill(marker, (byte) 0); }
    }

    private SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key key = store.getKey(ALIAS, null);
        if (key instanceof SecretKey) return (SecretKey) key;
        if (!create || exists(pending) || exists(committed)) throw unavailable();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private byte[] seal(byte[] plaintext, String purpose) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(aad(purpose));
            if (cipher.getIV() == null || cipher.getIV().length != 12) throw unavailable();
            byte[] ciphertext = cipher.doFinal(plaintext);
            try {
                byte[] result = new byte[MAGIC.length + 12 + ciphertext.length];
                System.arraycopy(MAGIC, 0, result, 0, MAGIC.length);
                System.arraycopy(cipher.getIV(), 0, result, MAGIC.length, 12);
                System.arraycopy(ciphertext, 0, result, MAGIC.length + 12, ciphertext.length);
                return result;
            } finally { Arrays.fill(ciphertext, (byte) 0); }
        } catch (Exception e) { throw unavailable(); }
    }

    private byte[] open(byte[] record, String purpose) throws IOException {
        if (record.length < 36 || record.length > MAX_BYTES
                || !Arrays.equals(Arrays.copyOf(record, MAGIC.length), MAGIC)) throw unavailable();
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false),
                    new GCMParameterSpec(128, record, MAGIC.length, 12));
            cipher.updateAAD(aad(purpose));
            return cipher.doFinal(record, MAGIC.length + 12, record.length - MAGIC.length - 12);
        } catch (Exception e) { throw unavailable(); }
    }

    private static byte[] aad(String purpose) {
        return ("nx-settings-recovery-v1:" + purpose).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] digest(byte[] bytes) throws IOException {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (Exception e) { throw unavailable(); }
    }

    private static byte[] read(AtomicFile file) throws IOException {
        try (FileInputStream input = file.openRead()) {
            long size = input.getChannel().size();
            if (size < 36 || size > MAX_BYTES) throw unavailable();
            byte[] result = new byte[(int) size];
            int offset = 0;
            while (offset < result.length) {
                int count = input.read(result, offset, result.length - offset);
                if (count <= 0) throw unavailable();
                offset += count;
            }
            if (input.read() != -1) throw unavailable();
            return result;
        }
    }

    private void write(AtomicFile file, byte[] record) throws IOException {
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            Os.fchmod(output.getFD(), 0600);
            output.write(record);
            output.getFD().sync();
            file.finishWrite(output);
            output = null;
            if (!Arrays.equals(record, read(file))) throw unavailable();
            syncDirectory(directory);
        } catch (Exception e) {
            if (output != null) file.failWrite(output);
            throw unavailable();
        }
    }

    private static void syncDirectory(File directory) throws IOException {
        FileDescriptor descriptor = null;
        try {
            // O_DIRECTORY is not exposed by the Android SDK. Check the opened
            // descriptor instead, without following links or blocking on a FIFO.
            descriptor = Os.open(directory.getPath(),
                    OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
            if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) throw unavailable();
            Os.fsync(descriptor);
        } catch (Exception e) { throw unavailable(); }
        finally { if (descriptor != null) try { Os.close(descriptor); } catch (Exception ignored) { } }
    }

    private static IOException unavailable() { return new IOException("Settings recovery is unavailable; files were preserved"); }
}
