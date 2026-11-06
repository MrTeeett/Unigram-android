package org.unigram.android.history;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public final class UnigramHistoryArchiveTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static UnigramHistoryArchive.Entry entry(int kind, long dialog, int message, long at, String text) {
        return new UnigramHistoryArchive.Entry(kind, dialog, 42, message, at, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void rejected(byte[] blob, long owner, SecretKey key) throws Exception {
        try {
            UnigramHistoryArchive.open(blob, owner, key);
            throw new AssertionError("Unauthenticated or malformed archive accepted");
        } catch (GeneralSecurityException | IOException expected) {
        }
    }

    public static void main(String[] args) throws Exception {
        check(!UnigramHistoryArchive.saveDeleted(false, 0, false), "capture must require opt-in");
        check(UnigramHistoryArchive.saveDeleted(true, 0, true), "all mode includes own messages");
        check(UnigramHistoryArchive.saveDeleted(true, 1, false), "incoming mode includes other people's messages");
        check(!UnigramHistoryArchive.saveDeleted(true, 1, true), "incoming mode excludes own messages");
        check(!UnigramHistoryArchive.saveDeleted(true, 2, false), "unknown mode must not enable capture");
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey key = generator.generateKey();
        long now = 1800000000L;
        UnigramHistoryArchive archive = new UnigramHistoryArchive();
        archive.add(entry(UnigramHistoryArchive.DELETED, -100, 7, now, "секретный текст"));
        archive.add(entry(UnigramHistoryArchive.DELETED, -200, 7, now, "другой чат"));
        archive.add(entry(UnigramHistoryArchive.REVISION, -100, 7, now, "первая версия"));
        archive.add(entry(UnigramHistoryArchive.REVISION, -100, 7, now, "первая версия"));
        archive.add(entry(UnigramHistoryArchive.REVISION, -100, 7, now, "вторая версия"));
        archive.add(entry(UnigramHistoryArchive.BOOKMARK, -100, 7, 1, "закладка"));
        check(archive.entries.size() == 5, "deduplication and dialog isolation");

        byte[] blob = archive.seal(123, key);
        check(!new String(blob, StandardCharsets.UTF_8).contains("секретный текст"), "plaintext on disk");
        check(!Arrays.equals(blob, archive.seal(123, key)), "encryption must use a fresh nonce");
        UnigramHistoryArchive restored = UnigramHistoryArchive.open(blob, 123, key);
        check(restored.entries.size() == 5, "restart roundtrip");
        check(restored.entries.get(0).topicId == 42, "topic roundtrip");
        rejected(blob, 124, key);
        rejected(blob, 123, generator.generateKey());
        for (int size : new int[]{0, 15, 31, blob.length - 1}) rejected(Arrays.copyOf(blob, size), 123, key);
        byte[] damaged = blob.clone();
        damaged[damaged.length - 1] ^= 1;
        rejected(damaged, 123, key);
        damaged = blob.clone();
        damaged[0] ^= 1;
        rejected(damaged, 123, key);

        restored.prune(now + 31 * 86400L, 30);
        check(restored.entries.size() == 1 && restored.entries.get(0).kind == UnigramHistoryArchive.BOOKMARK,
                "expired history must disappear without expiring bookmarks");
        for (int i = 1; i <= UnigramHistoryArchive.MAX_RECORDS + 5; i++) {
            restored.entries.add(entry(UnigramHistoryArchive.DELETED, -300, i, now, "text"));
        }
        restored.prune(now, 30);
        check(restored.entries.size() == UnigramHistoryArchive.MAX_RECORDS, "record quota");
        check(restored.entries.get(0).kind == UnigramHistoryArchive.BOOKMARK, "quota must preserve bookmarks");
        check(restored.entries.get(1).messageId == 7, "oldest history evicted first");
        UnigramHistoryArchive.open(restored.seal(123, key), 123, key);

        UnigramHistoryArchive oversized = new UnigramHistoryArchive();
        byte[] payload = new byte[UnigramHistoryArchive.MAX_MESSAGE_BYTES];
        for (int i = 1; i <= 70; i++) oversized.add(new UnigramHistoryArchive.Entry(1, -1, 0, i, now, payload));
        oversized.prune(now, 30);
        check(oversized.seal(123, key).length <= UnigramHistoryArchive.DEFAULT_BYTES, "default byte quota");
        UnigramHistoryArchive custom = new UnigramHistoryArchive();
        for (int i = 1; i <= 20; i++) custom.add(new UnigramHistoryArchive.Entry(1, -1, 0, i, now, payload));
        custom.prune(now, 30, 8 * 1024 * 1024);
        check(custom.entries.size() == 20, "larger custom budget retains messages");
        custom = UnigramHistoryArchive.open(custom.seal(123, key), 123, key);
        custom.prune(now, 30, 1024 * 1024);
        check(custom.entries.size() == 3 && custom.entries.get(0).messageId == 18,
                "shrinking budget after restart evicts oldest messages");
        check(custom.seal(123, key).length <= 1024 * 1024, "encrypted file obeys custom byte budget");
        try { custom.prune(now, 30, 0); throw new AssertionError("invalid budget accepted"); }
        catch (IOException expected) { }
        System.out.println("Unigram history: encrypted restart, account/key isolation, corruption, deduplication, retention and quotas passed");
    }
}
