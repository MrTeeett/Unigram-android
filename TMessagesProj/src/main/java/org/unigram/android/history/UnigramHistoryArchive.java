package org.unigram.android.history;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class UnigramHistoryArchive {
    public static final int DELETED = 1, REVISION = 2, BOOKMARK = 3;
    public static final int MAX_RECORDS = 65536, DEFAULT_BYTES = 16 * 1024 * 1024;
    public static final int MAX_BYTES = 256 * 1024 * 1024;
    public static final int MAX_MESSAGE_BYTES = 256 * 1024;
    private static final int MAGIC = 0x4e584831, VERSION = 1;

    public static boolean saveDeleted(boolean enabled, int mode, boolean outgoing) {
        return enabled && (mode == 0 || mode == 1 && !outgoing);
    }

    public static final class Entry {
        public final int kind, messageId;
        public final long dialogId, topicId, savedAt;
        public final byte[] message;

        public Entry(int kind, long dialogId, long topicId, int messageId, long savedAt, byte[] message) {
            this.kind = kind;
            this.dialogId = dialogId;
            this.topicId = topicId;
            this.messageId = messageId;
            this.savedAt = savedAt;
            this.message = message.clone();
        }
    }

    public final ArrayList<Entry> entries = new ArrayList<>();

    public void add(Entry entry) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry previous = entries.get(i);
            if (previous.kind != entry.kind || previous.dialogId != entry.dialogId
                    || previous.messageId != entry.messageId) continue;
            if (entry.kind == REVISION) {
                if (Arrays.equals(previous.message, entry.message)) return;
            } else {
                entries.remove(i);
            }
        }
        entries.add(entry);
    }

    public void prune(long now, int days) throws IOException {
        prune(now, days, DEFAULT_BYTES);
    }

    public void prune(long now, int days, int limitBytes) throws IOException {
        if (limitBytes < 1024 * 1024 || limitBytes > MAX_BYTES) throw new IOException("Invalid history limit");
        long cutoff = now - days * 86400L;
        entries.removeIf(e -> e.kind != BOOKMARK && e.savedAt < cutoff);
        long bytes = 0;
        for (Entry entry : entries) bytes += entry.message.length + 40;
        for (java.util.Iterator<Entry> iterator = entries.iterator(); iterator.hasNext()
                && (entries.size() > MAX_RECORDS || bytes > limitBytes - 1024);) {
            Entry entry = iterator.next();
            if (entry.kind != BOOKMARK) {
                bytes -= entry.message.length + 40;
                iterator.remove();
            }
        }
        if (entries.size() > MAX_RECORDS || bytes > limitBytes - 1024) throw new IOException("History quota exceeded");
    }

    public byte[] seal(long owner, SecretKey key) throws IOException, GeneralSecurityException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream stream = new DataOutputStream(buffer)) {
            stream.writeInt(VERSION);
            stream.writeLong(owner);
            stream.writeInt(entries.size());
            for (Entry entry : entries) {
                stream.writeInt(entry.kind);
                stream.writeLong(entry.dialogId);
                stream.writeLong(entry.topicId);
                stream.writeInt(entry.messageId);
                stream.writeLong(entry.savedAt);
                stream.writeInt(entry.message.length);
                stream.write(entry.message);
            }
        }
        byte[] plaintext = buffer.toByteArray();
        if (plaintext.length > MAX_BYTES) throw new IOException("History quota exceeded");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            cipher.updateAAD(aad(owner));
            byte[] ciphertext = cipher.doFinal(plaintext);
            buffer.reset();
            try (DataOutputStream stream = new DataOutputStream(buffer)) {
                stream.writeInt(MAGIC);
                stream.write(cipher.getIV());
                stream.write(ciphertext);
            }
            return buffer.toByteArray();
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    public static UnigramHistoryArchive open(byte[] blob, long owner, SecretKey key)
            throws IOException, GeneralSecurityException {
        if (blob.length < 32 || blob.length > MAX_BYTES + 64) throw new IOException("Invalid history size");
        ByteBuffer header = ByteBuffer.wrap(blob);
        if (header.getInt() != MAGIC) throw new IOException("Unknown history format");
        byte[] iv = new byte[12];
        header.get(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad(owner));
        byte[] plaintext = cipher.doFinal(blob, 16, blob.length - 16);
        try (DataInputStream stream = new DataInputStream(new ByteArrayInputStream(plaintext))) {
            if (stream.readInt() != VERSION || stream.readLong() != owner) throw new IOException("Unknown history version or owner");
            int count = stream.readInt();
            if (count < 0 || count > MAX_RECORDS) throw new IOException("Invalid history count");
            UnigramHistoryArchive result = new UnigramHistoryArchive();
            for (int i = 0; i < count; i++) {
                int kind = stream.readInt();
                long dialog = stream.readLong(), topic = stream.readLong();
                int message = stream.readInt();
                long savedAt = stream.readLong();
                int length = stream.readInt();
                if (kind < DELETED || kind > BOOKMARK || dialog == 0 || message <= 0
                        || length <= 0 || length > MAX_MESSAGE_BYTES || length > stream.available()) {
                    throw new IOException("Invalid history record");
                }
                byte[] payload = new byte[length];
                stream.readFully(payload);
                result.entries.add(new Entry(kind, dialog, topic, message, savedAt, payload));
            }
            if (stream.read() != -1) throw new IOException("Invalid history tail");
            return result;
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private static byte[] aad(long owner) {
        return ByteBuffer.allocate(16).putInt(MAGIC).putInt(VERSION).putLong(owner).array();
    }
}
