package org.unigram.android.security;

import android.util.AtomicFile;

import org.telegram.messenger.FileLoader;
import org.telegram.messenger.Utilities;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class UnigramEncryptedMedia {
    private static final int CHUNK = 64 * 1024;
    private static final int TAG = 32;
    private static final int HEADER = 60;
    private static final int VERSION = 1;

    private UnigramEncryptedMedia() { }

    public static void removeLegacyKeys() throws IOException {
        removeLegacyKeys(FileLoader.getInternalCacheDir());
    }

    public static void removeLegacyKeys(File directory) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException();
        for (File file : files) {
            if (!file.isFile() || !file.getName().endsWith(".enc.key")) continue;
            byte[] header = new byte[8];
            try (FileInputStream input = new FileInputStream(file)) {
                if (input.read(header) == header.length && UnigramDeviceProfile.isProtected(header)) continue;
                if (file.length() >= HEADER
                        && ByteBuffer.wrap(header).getInt() == VERSION) continue;
            }
            if (!file.delete()) throw new IOException("Could not remove obsolete media key");
        }
    }

    public static File keyFile(File file) {
        File parent = file.getParentFile();
        if (parent != null && parent.getParentFile() != null
                && parent.getParentFile().equals(new File(FileLoader.getInternalCacheDir(), "unigram-transcription"))) {
            return new File(parent, file.getName() + ".key");
        }
        return new File(FileLoader.getInternalCacheDir(), file.getName() + ".key");
    }

    public static void migrateKeys(File directory) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException();
        for (File file : files) {
            if (file.isDirectory()) {
                if (file.getCanonicalFile().equals(new File(directory.getCanonicalFile(), file.getName()))) migrateKeys(file);
            } else if (file.getName().endsWith(".enc.key")
                    || directory.getPath().contains(File.separator + "unigram-transcription" + File.separator)
                    && file.getName().endsWith(".key")) {
                AtomicFile atomic = new AtomicFile(file);
                byte[] blob = UnigramDeviceProfile.read(atomic);
                if (UnigramDeviceProfile.isProtected(blob) == UnigramDeviceProfile.isEncryptionEnabled()) continue;
                byte[] record;
                try {
                    record = UnigramDeviceProfile.isProtected(blob)
                            ? UnigramDeviceProfile.openCacheRecord(purpose(file), blob) : blob.clone();
                } catch (IOException e) {
                    atomic.delete();
                    if (UnigramDeviceProfile.exists(atomic)) throw e;
                    continue;
                }
                if (record.length < HEADER || ByteBuffer.wrap(record).getInt() != VERSION) {
                    Arrays.fill(record, (byte) 0);
                    atomic.delete();
                    if (UnigramDeviceProfile.exists(atomic)) throw new IOException("Invalid media metadata was not removed");
                    continue;
                }
                try { UnigramDeviceProfile.write(atomic, UnigramDeviceProfile.seal(purpose(file), record)); }
                finally { Arrays.fill(record, (byte) 0); }
            }
        }
    }

    private static String purpose(File keyFile) { return "media-auth:" + keyFile.getName(); }

    private static byte[] authenticate(byte[] key, long index, byte[] data, int offset, int length) throws Exception {
        Mac derivation = Mac.getInstance("HmacSHA256");
        derivation.init(new SecretKeySpec(key, "HmacSHA256"));
        byte[] secret = derivation.doFinal("unigram-media-chunk-v1".getBytes(StandardCharsets.US_ASCII));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update(ByteBuffer.allocate(12).putLong(index).putInt(length).array());
            mac.update(data, offset, length);
            return mac.doFinal();
        } finally { Arrays.fill(secret, (byte) 0); }
    }

    public static final class Writer {
        public final byte[] key = new byte[32];
        public final byte[] iv = new byte[16];
        private final byte[] chunk = new byte[CHUNK];
        private final ByteArrayOutputStream tags = new ByteArrayOutputStream();
        private int used;
        private long size;
        private boolean finished;

        public Writer() {
            SecureRandom random = new SecureRandom();
            random.nextBytes(key);
            random.nextBytes(iv);
            Arrays.fill(iv, 12, 16, (byte) 0);
        }

        public void add(ByteBuffer ciphertext, long offset) throws Exception {
            if (finished || offset != size) throw new IOException("Invalid encrypted media write order");
            ByteBuffer data = ciphertext.duplicate();
            while (data.hasRemaining()) {
                int amount = Math.min(data.remaining(), CHUNK - used);
                data.get(chunk, used, amount);
                used += amount;
                size += amount;
                if (size > Integer.MAX_VALUE) throw new IOException("Encrypted media too large");
                if (used == CHUNK) {
                    tags.write(authenticate(key, tags.size() / TAG, chunk, 0, used));
                    used = 0;
                }
            }
        }

        public void finish(File keyFile) throws Exception {
            if (finished) return;
            if (used != 0) tags.write(authenticate(key, tags.size() / TAG, chunk, 0, used));
            byte[] record = ByteBuffer.allocate(HEADER + tags.size()).putInt(VERSION)
                    .put(key).put(iv).putLong(size).put(tags.toByteArray()).array();
            try { UnigramDeviceProfile.write(new AtomicFile(keyFile), UnigramDeviceProfile.seal(purpose(keyFile), record)); }
            finally { Arrays.fill(record, (byte) 0); Arrays.fill(chunk, (byte) 0); }
            finished = true;
        }
    }

    private static final class Metadata {
        final byte[] key;
        final byte[] iv;
        final byte[] tags;
        final long size;

        Metadata(File keyFile) throws Exception {
            byte[] record = UnigramDeviceProfile.openCacheRecord(purpose(keyFile), UnigramDeviceProfile.read(new AtomicFile(keyFile)));
            try {
                ByteBuffer data = ByteBuffer.wrap(record);
                if (record.length < HEADER || data.getInt() != VERSION) throw new IOException();
                key = new byte[32]; data.get(key);
                iv = new byte[16]; data.get(iv);
                size = data.getLong();
                if (size < 0 || size > Integer.MAX_VALUE
                        || data.remaining() != ((size + CHUNK - 1) / CHUNK) * TAG) throw new IOException();
                tags = new byte[data.remaining()]; data.get(tags);
            } finally { Arrays.fill(record, (byte) 0); }
        }

        void verify(long index, byte[] data, int offset, int length) throws Exception {
            byte[] expected = Arrays.copyOfRange(tags, (int) index * TAG, ((int) index + 1) * TAG);
            if (!MessageDigest.isEqual(expected, authenticate(key, index, data, offset, length))) {
                throw new IOException("Encrypted media authentication failed");
            }
        }
    }

    public static boolean ready(File file) {
        try { return new Metadata(keyFile(file)).size == file.length(); }
        catch (Exception e) { return false; }
    }

    public static final class Reader implements AutoCloseable {
        private final Metadata metadata;
        private final RandomAccessFile input;
        private final byte[] chunk = new byte[CHUNK];
        private long index = -1;
        private boolean closed;

        public Reader(File file, File keyFile) throws IOException {
            try { metadata = new Metadata(keyFile); }
            catch (Exception e) { throw new IOException(e); }
            input = new RandomAccessFile(file, "r");
            if (input.length() != metadata.size) { input.close(); throw new IOException(); }
        }

        public long size() { return metadata.size; }

        public synchronized int readAt(long position, byte[] output, int offset, int length) throws IOException {
            if (closed) throw new IOException("Encrypted media reader is closed");
            if (position < 0 || offset < 0 || length < 0 || offset > output.length - length) throw new IOException();
            if (length == 0) return 0;
            if (position >= metadata.size) return -1;
            int total = (int) Math.min(length, metadata.size - position);
            int copied = 0;
            try {
                while (copied < total) {
                    long next = position / CHUNK;
                    int size = (int) Math.min(CHUNK, metadata.size - next * CHUNK);
                    if (index != next) {
                        input.seek(next * CHUNK);
                        input.readFully(chunk, 0, size);
                        metadata.verify(next, chunk, 0, size);
                        Utilities.aesCtrDecryptionByteArray(chunk, metadata.key, metadata.iv.clone(), 0, size, (int) (next * CHUNK));
                        index = next;
                    }
                    int start = (int) (position % CHUNK);
                    int amount = Math.min(total - copied, size - start);
                    System.arraycopy(chunk, start, output, offset + copied, amount);
                    copied += amount;
                    position += amount;
                }
                return total;
            } catch (Exception e) { throw new IOException(e); }
        }

        @Override public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            Arrays.fill(chunk, (byte) 0);
            Arrays.fill(metadata.key, (byte) 0);
            input.close();
        }
    }

    public static void decryptBuffer(byte[] bytes, int offset, int length, File keyFile) throws Exception {
        Metadata metadata = new Metadata(keyFile);
        try {
            if (offset < 0 || length != metadata.size || offset > bytes.length - length) throw new IOException();
            for (int pos = 0; pos < length; pos += CHUNK) {
                metadata.verify(pos / CHUNK, bytes, offset + pos, Math.min(CHUNK, length - pos));
            }
            Utilities.aesCtrDecryptionByteArray(bytes, metadata.key, metadata.iv.clone(), offset, length, 0);
        } finally { Arrays.fill(metadata.key, (byte) 0); }
    }
}
