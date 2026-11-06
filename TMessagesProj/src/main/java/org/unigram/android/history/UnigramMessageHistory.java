package org.unigram.android.history;

import android.util.AtomicFile;
import android.util.Base64;

import org.unigram.android.security.UnigramSecretStore;
import org.unigram.android.settings.UnigramChatSettings;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ChatActivity;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Comparator;
import java.util.function.Consumer;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

public final class UnigramMessageHistory {
    private static final DispatchQueue QUEUE = new DispatchQueue("nx-message-history");
    private static final HashMap<Long, UnigramHistoryArchive> ARCHIVES = new HashMap<>();
    private static final HashMap<Long, Long> ARCHIVE_REVISIONS = new HashMap<>();
    private static long revisionSerial;
    private static final HashMap<Integer, ArrayList<Runnable>> LISTENERS = new HashMap<>();
    private static final java.util.concurrent.atomic.AtomicIntegerArray EPOCHS =
            new java.util.concurrent.atomic.AtomicIntegerArray(UserConfig.MAX_ACCOUNT_COUNT);

    private UnigramMessageHistory() {}

    public static void addListener(int account, Runnable listener) {
        LISTENERS.computeIfAbsent(account, key -> new ArrayList<>()).add(listener);
    }

    public static void removeListener(int account, Runnable listener) {
        ArrayList<Runnable> listeners = LISTENERS.get(account);
        if (listeners != null) listeners.remove(listener);
    }

    private static void changed(int account, long owner, int epoch) {
        AndroidUtilities.runOnUIThread(() -> {
            if (!active(account, owner, epoch)) return;
            org.unigram.android.settings.UnigramServerSync.historyChanged(account);
            ArrayList<Runnable> listeners = LISTENERS.get(account);
            if (listeners != null) for (Runnable listener : new ArrayList<>(listeners)) listener.run();
        });
    }

    private static int limitBytes() {
        return Integer.parseInt(UnigramChatSettings.text("MessageHistoryLimitMB")) * 1024 * 1024;
    }

    // Called only by the serial server worker. All archive I/O stays on QUEUE.
    private static <T> T onQueue(java.util.concurrent.Callable<T> action) throws Exception {
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(action);
        QUEUE.postRunnable(task);
        try { return task.get(30, java.util.concurrent.TimeUnit.SECONDS); }
        catch (Exception failed) { task.cancel(false); throw failed; }
    }

    public static java.util.Map<String, Long> serverChats(int account, java.util.function.BooleanSupplier allowed) throws Exception {
        final int epoch = generation(account);
        final long owner = UserConfig.getInstance(account).getClientUserId();
        return onQueue(() -> {
            if (!active(account, owner, epoch) || !allowed.getAsBoolean()) throw new IllegalStateException();
            java.util.Map<String, Long> result = new java.util.TreeMap<>();
            for (UnigramHistoryArchive.Entry entry : pruned(account, owner, epoch).entries) {
                if (entry.kind != UnigramHistoryArchive.DELETED) continue;
                TLRPC.Message message = deserialize(entry, owner);
                if (message == null || !eligible(message, entry.dialogId)) continue;
                if (UnigramHistoryArchive.saveDeleted(UnigramChatSettings.bool("EnableSaveDeletedMessages"),
                        UnigramChatSettings.integer("SaveDeletedMessagesMode"), message.out)) {
                    result.put(UnigramHistoryTransfer.chatPeer(entry.dialogId, message), entry.dialogId);
                }
            }
            return result;
        });
    }

    public static final class ChatExport {
        public final long revision;
        public final ArrayList<byte[]> pages;
        public final String policy;
        ChatExport(long revision, ArrayList<byte[]> pages, String policy) {
            this.revision = revision; this.pages = pages; this.policy = policy;
        }
    }

    public static ChatExport exportChat(int account, long dialog, String peer, boolean test, long knownRevision, String knownPolicy,
            java.util.function.BooleanSupplier allowed) throws Exception {
        final int epoch = generation(account);
        final long owner = UserConfig.getInstance(account).getClientUserId();
        return onQueue(() -> {
            if (!active(account, owner, epoch) || !allowed.getAsBoolean()) throw new IllegalStateException();
            final int retention, mode, limit;
            final boolean enabled;
            final String policy;
            synchronized (org.unigram.android.settings.UnigramSettingsTransfer.WRITER_LOCK) {
                retention = UnigramChatSettings.integer("MessageHistoryRetention");
                mode = UnigramChatSettings.integer("SaveDeletedMessagesMode");
                String megabytes = UnigramChatSettings.text("MessageHistoryLimitMB");
                limit = Integer.parseInt(megabytes) * 1024 * 1024;
                enabled = UnigramChatSettings.bool("EnableSaveDeletedMessages");
                policy = retention + ":" + megabytes + ":" + mode + ":" + enabled;
            }
            UnigramHistoryArchive archive = pruned(account, owner, epoch, retention, limit);
            long revision = ARCHIVE_REVISIONS.get(owner);
            if (revision == knownRevision && policy.equals(knownPolicy)) return new ChatExport(revision, new ArrayList<>(), policy);
            ArrayList<UnigramHistoryArchive.Entry> entries = new ArrayList<>();
            for (UnigramHistoryArchive.Entry entry : archive.entries) {
                if (entry.kind != UnigramHistoryArchive.DELETED || entry.dialogId != dialog) continue;
                TLRPC.Message message = deserialize(entry, owner);
                if (message != null && eligible(message, dialog)
                        && UnigramHistoryArchive.saveDeleted(enabled, mode, message.out)) entries.add(entry);
            }
            return new ChatExport(revision, UnigramHistoryTransfer.encode(owner, test, peer, entries), policy);
        });
    }

    public static void importChat(int account, long dialog, String peer, boolean test, byte[] part,
            java.util.function.BooleanSupplier allowed) throws Exception {
        final int epoch = generation(account);
        final long owner = UserConfig.getInstance(account).getClientUserId();
        onQueue(() -> {
            if (!active(account, owner, epoch) || !allowed.getAsBoolean()) throw new IllegalStateException();
            ArrayList<UnigramHistoryArchive.Entry> incoming = UnigramHistoryTransfer.decode(account, owner, test, dialog, peer, part);
            UnigramHistoryArchive next = new UnigramHistoryArchive();
            next.entries.addAll(load(owner).entries);
            boolean updated = false;
            for (UnigramHistoryArchive.Entry entry : incoming) {
                UnigramHistoryArchive.Entry prior = null;
                for (UnigramHistoryArchive.Entry existing : next.entries) {
                    if (existing.kind == UnigramHistoryArchive.DELETED && existing.dialogId == dialog && existing.messageId == entry.messageId) { prior = existing; break; }
                }
                // A deleted message is immutable. Keep an existing local copy
                // (including its attachment paths) instead of echoing imports.
                if (prior != null) continue;
                next.add(entry); updated = true;
            }
            if (updated) {
                next.entries.sort(Comparator.comparingLong(entry -> entry.savedAt));
                next.prune(System.currentTimeMillis() / 1000, UnigramChatSettings.integer("MessageHistoryRetention"), limitBytes());
                if (!active(account, owner, epoch) || !allowed.getAsBoolean()) throw new IllegalStateException();
                write(owner, next, true);
                changed(account, owner, epoch);
            }
            return true;
        });
    }

    public static void settingsChanged() {
        for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
            final int slot = account;
            final int epoch = generation(slot);
            final long owner = UserConfig.getInstance(slot).getClientUserId();
            if (active(slot, owner, epoch)) QUEUE.postRunnable(() -> mutate(slot, owner, epoch, archive -> {}, null));
        }
    }

    public static void changeLimit(String value, Consumer<Boolean> callback) {
        final int limit;
        try {
            limit = Integer.parseInt(value.trim());
            if (limit < 1 || limit > 256) throw new NumberFormatException();
        } catch (NumberFormatException invalid) { callback.accept(false); return; }
        final int[] epochs = new int[UserConfig.MAX_ACCOUNT_COUNT];
        final long[] owners = new long[UserConfig.MAX_ACCOUNT_COUNT];
        for (int account = 0; account < owners.length; account++) {
            epochs[account] = generation(account);
            long owner = UserConfig.getInstance(account).getClientUserId();
            if (active(account, owner, epochs[account])) owners[account] = owner;
        }
        QUEUE.postRunnable(() -> {
            boolean success = true;
            try {
                for (int account = 0; account < owners.length; account++) {
                    if (owners[account] == 0) continue;
                    if (!active(account, owners[account], epochs[account])) throw new IllegalStateException();
                    UnigramHistoryArchive next = new UnigramHistoryArchive();
                    next.entries.addAll(load(owners[account]).entries);
                    next.prune(System.currentTimeMillis() / 1000, UnigramChatSettings.integer("MessageHistoryRetention"), limit * 1024 * 1024);
                }
            } catch (Exception unavailable) { success = false; }
            final boolean allowed = success;
            AndroidUtilities.runOnUIThread(() -> {
                boolean saved = allowed;
                for (int account = 0; account < owners.length; account++) {
                    if (owners[account] != 0 && !active(account, owners[account], epochs[account])) saved = false;
                }
                if (saved) {
                    try { UnigramChatSettings.set("MessageHistoryLimitMB", Integer.toString(limit)); }
                    catch (Exception unavailable) { saved = false; }
                }
                callback.accept(saved);
            });
        });
    }

    public static MessageObject retainVisible(int account, MessageObject message, Runnable failed) {
        if (message.unigramDeleted) return message;
        if (!UnigramHistoryArchive.saveDeleted(UnigramChatSettings.bool("EnableSaveDeletedMessages"),
                UnigramChatSettings.integer("SaveDeletedMessagesMode"), message.isOut())
                || !eligible(message.messageOwner, message.getDialogId())) return null;
        UnigramHistoryArchive.Entry entry = snapshot(account, message.messageOwner, message.getDialogId(), UnigramHistoryArchive.DELETED);
        if (entry == null) return null;
        final int epoch = generation(account);
        final long owner = UserConfig.getInstance(account).getClientUserId();
        if (!active(account, owner, epoch)) return null;
        TLRPC.Message local = deserialize(entry, owner);
        if (local == null) return null;
        local.unread = false; local.media_unread = false;
        MessageObject copy = new MessageObject(account, local, true, false);
        copy.unigramDeleted = true;
        copy.replyMessageObject = message.replyMessageObject;
        copy.isMediaSpoilersRevealed = message.isMediaSpoilersRevealed;
        QUEUE.postRunnable(() -> mutate(account, owner, epoch, archive -> archive.add(entry), success -> {
            if (!success && active(account, owner, epoch)) failed.run();
        }));
        return copy;
    }

    public static final class Page {
        public final ArrayList<MessageObject> messages;
        public final int count;
        public final boolean more;

        private Page(ArrayList<MessageObject> messages, int count, boolean more) {
            this.messages = messages; this.count = count; this.more = more;
        }
    }

    public static void mergePage(int account, long dialog, long topic, ArrayList<MessageObject> source,
            int requested, int loadType, int before, int after, int anchor, boolean end, Consumer<Page> callback) {
        final int epoch = generation(account);
        final long owner = UserConfig.getInstance(account).getClientUserId();
        final ArrayList<MessageObject> original = new ArrayList<>(source);
        QUEUE.postRunnable(() -> {
            ArrayList<UnigramHistoryArchive.Entry> saved = new ArrayList<>();
            try {
                if (!active(account, owner, epoch)) return;
                UnigramHistoryArchive archive = pruned(account, owner, epoch);
                int low = Integer.MAX_VALUE, high = 0;
                for (MessageObject message : original) {
                    if (message.getId() > 0) {
                        low = Math.min(low, message.getId());
                        high = Math.max(high, message.getId());
                    }
                }
                if (loadType == 0) {
                    high = before == Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.max(high, before);
                    if (end || original.isEmpty()) low = 0;
                } else if (loadType == 1) {
                    low = after <= 0 ? Math.min(low, 0) : Math.min(low, after);
                    if (end || original.isEmpty()) high = Integer.MAX_VALUE;
                } else if (original.isEmpty()) {
                    low = 0; high = Integer.MAX_VALUE;
                } else if (end && loadType == 2) {
                    high = Integer.MAX_VALUE;
                }
                for (UnigramHistoryArchive.Entry entry : archive.entries) {
                    if (entry.kind == UnigramHistoryArchive.DELETED && entry.dialogId == dialog
                            && (topic == 0 || topic == entry.topicId) && entry.messageId >= low && entry.messageId <= high) saved.add(entry);
                }
            } catch (Exception unavailable) { saved.clear(); }
            final ArrayList<UnigramHistoryArchive.Entry> entries = saved;
            AndroidUtilities.runOnUIThread(() -> {
                if (!active(account, owner, epoch)) return;
                HashMap<Integer, MessageObject> merged = new HashMap<>();
                for (MessageObject message : original) merged.put(message.getId(), message);
                for (UnigramHistoryArchive.Entry entry : entries) {
                    MessageObject object = merged.get(entry.messageId);
                    if (object == null || !object.unigramDeleted) {
                        TLRPC.Message message = deserialize(entry, owner);
                        if (!eligible(message, dialog)) continue;
                        message.unread = false; message.media_unread = false;
                        object = new MessageObject(account, message, true, false);
                    }
                    object.unigramDeleted = true; object.deleted = false; object.forceUpdate = true;
                    merged.put(entry.messageId, object);
                }
                ArrayList<MessageObject> messages = new ArrayList<>(merged.values());
                messages.sort(Comparator.comparingInt((MessageObject message) -> message.messageOwner.date)
                        .thenComparingInt(MessageObject::getId).reversed());
                int limit = Math.max(200, original.size());
                boolean more = messages.size() > limit;
                int count = requested + messages.size() - original.size();
                if (more) {
                    int start = loadType == 1 ? messages.size() - limit : 0;
                    if (loadType != 0 && loadType != 1 && anchor > 0) {
                        for (int i = 0; i < messages.size(); i++) if (messages.get(i).getId() <= anchor) {
                            start = Math.max(0, Math.min(messages.size() - limit, i - limit / 2)); break;
                        }
                    }
                    messages = new ArrayList<>(messages.subList(start, start + limit));
                    count = messages.size();
                }
                callback.accept(new Page(messages, count, more));
            });
        });
    }

    public static void deletedIds(int account, long dialog, Consumer<HashSet<Integer>> callback) {
        final int epoch = generation(account);
        final long owner = UserConfig.getInstance(account).getClientUserId();
        QUEUE.postRunnable(() -> {
            HashSet<Integer> ids = new HashSet<>();
            try {
                if (!active(account, owner, epoch)) return;
                for (UnigramHistoryArchive.Entry entry : pruned(account, owner, epoch).entries) {
                    if (entry.kind == UnigramHistoryArchive.DELETED && entry.dialogId == dialog) ids.add(entry.messageId);
                }
            } catch (Exception unavailable) { ids = null; }
            final HashSet<Integer> result = ids;
            AndroidUtilities.runOnUIThread(() -> { if (active(account, owner, epoch)) callback.accept(result); });
        });
    }

    private static UnigramHistoryArchive pruned(int account, long owner, int epoch) throws Exception {
        return pruned(account, owner, epoch, UnigramChatSettings.integer("MessageHistoryRetention"), limitBytes());
    }

    private static UnigramHistoryArchive pruned(int account, long owner, int epoch, int retention, int limit) throws Exception {
        UnigramHistoryArchive archive = load(owner);
        UnigramHistoryArchive next = new UnigramHistoryArchive();
        next.entries.addAll(archive.entries);
        next.prune(System.currentTimeMillis() / 1000, retention, limit);
        if (next.entries.size() != archive.entries.size()) {
            if (!active(account, owner, epoch)) throw new IllegalStateException();
            write(owner, next, false);
            changed(account, owner, epoch);
            return next;
        }
        return archive;
    }

    public static int generation(int account) {
        return EPOCHS.get(account);
    }

    public static boolean eligible(TLRPC.Message message, long dialogId) {
        return message != null && message.id > 0 && dialogId != 0
                && !DialogObject.isEncryptedDialog(dialogId)
                && !(message instanceof TLRPC.TL_messageService)
                && !(message instanceof TLRPC.TL_messageEmpty)
                && !MessageObject.isEphemeral(message) && !message.from_scheduled
                && message.ttl == 0 && message.ttl_period == 0
                && (message.media == null || message.media.ttl_seconds == 0);
    }

    public static void captureDeletion(int account, SQLiteDatabase database, long dialogId,
            ArrayList<Integer> ids, int mode) {
        if (mode != ChatActivity.MODE_DEFAULT || !UnigramChatSettings.bool("EnableSaveDeletedMessages")) return;
        capture(account, database, dialogId, ids, UnigramHistoryArchive.DELETED);
    }

    public static void captureRevision(int account, SQLiteDatabase database, TLRPC.Message incoming) {
        if (!UnigramChatSettings.bool("EnableSaveEditedMessages") || incoming.edit_date == 0
                || !eligible(incoming, MessageObject.getDialogId(incoming))) return;
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        if (!active(account, owner, epoch)) return;
        SQLiteCursor cursor = null;
        try {
            cursor = database.queryFinalized("SELECT data FROM messages_v2 WHERE uid = "
                    + incoming.dialog_id + " AND mid = " + incoming.id);
            if (cursor.next()) {
                TLRPC.Message previous = readMessage(cursor, 0, owner);
                if (previous != null && !java.util.Arrays.equals(content(previous), content(incoming))) {
                    UnigramHistoryArchive.Entry entry = snapshot(account, previous, incoming.dialog_id, UnigramHistoryArchive.REVISION);
                    if (entry != null) QUEUE.postRunnable(() -> mutate(account, owner, epoch,
                            archive -> archive.add(entry), null));
                }
            }
        } catch (Exception ignored) {
            FileLog.e("Unigram could not capture a message revision");
        } finally {
            if (cursor != null) cursor.dispose();
        }
    }

    private static void capture(int account, SQLiteDatabase database, long dialogId,
            ArrayList<Integer> ids, int kind) {
        if (ids == null || ids.isEmpty()) return;
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        if (!active(account, owner, epoch)) return;
        ArrayList<UnigramHistoryArchive.Entry> entries = new ArrayList<>();
        try {
            for (int offset = 0; offset < ids.size(); offset += 100) {
                String joined = android.text.TextUtils.join(",", ids.subList(offset, Math.min(ids.size(), offset + 100)));
                String scope = dialogId == 0 ? "is_channel = 0" : "uid = " + dialogId;
                SQLiteCursor cursor = database.queryFinalized("SELECT data, uid FROM messages_v2 WHERE "
                        + scope + " AND mid IN(" + joined + ")");
                try {
                    while (cursor.next()) {
                        TLRPC.Message message = readMessage(cursor, 0, owner);
                        UnigramHistoryArchive.Entry entry = snapshot(account, message, cursor.longValue(1), kind);
                        if (entry != null) entries.add(entry);
                    }
                } finally {
                    cursor.dispose();
                }
            }
            QUEUE.postRunnable(() -> mutate(account, owner, epoch, archive -> {
                for (UnigramHistoryArchive.Entry entry : entries) archive.add(entry);
            }, null));
        } catch (Exception ignored) {
            FileLog.e("Unigram could not capture deleted messages");
        }
    }

    private static TLRPC.Message readMessage(SQLiteCursor cursor, int column, long owner) throws org.telegram.SQLite.SQLiteException {
        NativeByteBuffer buffer = cursor.byteBufferValue(column);
        if (buffer == null) return null;
        try {
            TLRPC.Message message = TLRPC.Message.TLdeserialize(buffer, buffer.readInt32(false), false);
            if (message != null) message.readAttachPath(buffer, owner);
            return message;
        } finally {
            buffer.reuse();
        }
    }

    private static byte[] content(TLRPC.Message message) {
        SerializedData data = new SerializedData();
        try {
            data.writeString(message.message == null ? "" : message.message);
            data.writeBool(message.media != null);
            if (message.media != null) message.media.serializeToStream(data);
            data.writeInt32(message.entities.size());
            for (TLRPC.MessageEntity entity : message.entities) entity.serializeToStream(data);
            return data.toByteArray();
        } finally {
            data.cleanup();
        }
    }

    private static UnigramHistoryArchive.Entry snapshot(int account, TLRPC.Message message, long dialogId, int kind) {
        if (!eligible(message, dialogId)) return null;
        if (kind == UnigramHistoryArchive.DELETED && !UnigramHistoryArchive.saveDeleted(true,
                UnigramChatSettings.integer("SaveDeletedMessagesMode"), MessageObject.isOut(message))) return null;
        SerializedData data = new SerializedData();
        try {
            message.serializeToStream(data);
            byte[] bytes = data.toByteArray();
            if (bytes.length > UnigramHistoryArchive.MAX_MESSAGE_BYTES) return null;
            return new UnigramHistoryArchive.Entry(kind, dialogId,
                    MessageObject.getTopicId(account, message, false), message.id,
                    System.currentTimeMillis() / 1000, bytes);
        } finally {
            data.cleanup();
        }
    }

    public static void save(int account, TLRPC.Message message, long dialogId, int kind, Consumer<Boolean> callback) {
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        UnigramHistoryArchive.Entry entry = snapshot(account, message, dialogId, kind);
        if (entry == null) {
            if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.accept(false));
            return;
        }
        QUEUE.postRunnable(() -> mutate(account, owner, epoch, archive -> archive.add(entry), callback));
    }

    public static void remove(int account, UnigramHistoryArchive.Entry selected, Consumer<Boolean> callback) {
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        QUEUE.postRunnable(() -> mutate(account, owner, epoch, archive -> archive.entries.removeIf(entry ->
                entry.dialogId == selected.dialogId && entry.messageId == selected.messageId
                        && entry.kind == selected.kind && entry.savedAt == selected.savedAt
                        && java.util.Arrays.equals(entry.message, selected.message)), callback));
    }

    public static void removeDeleted(int account, long dialogId, int messageId, Consumer<Boolean> callback) {
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        QUEUE.postRunnable(() -> mutate(account, owner, epoch, archive -> archive.entries.removeIf(entry ->
                entry.kind == UnigramHistoryArchive.DELETED && entry.dialogId == dialogId && entry.messageId == messageId), callback));
    }

    public static void clearDeleted(int account, long dialogId, long mergedDialogId, Consumer<Boolean> callback) {
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        QUEUE.postRunnable(() -> mutate(account, owner, epoch, archive -> archive.entries.removeIf(entry ->
                (entry.dialogId == dialogId || mergedDialogId != 0 && entry.dialogId == mergedDialogId)
                        && entry.kind != UnigramHistoryArchive.BOOKMARK), callback));
    }

    public static void list(int account, long dialogId, long mergedDialogId, long topicId, int kind,
            int messageId, int offset, String query, Consumer<ArrayList<UnigramHistoryArchive.Entry>> callback) {
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        QUEUE.postRunnable(() -> {
            ArrayList<UnigramHistoryArchive.Entry> result = new ArrayList<>();
            try {
                if (!active(account, owner, epoch)) throw new IllegalStateException();
                UnigramHistoryArchive archive = load(owner);
                UnigramHistoryArchive next = new UnigramHistoryArchive();
                next.entries.addAll(archive.entries);
                next.prune(System.currentTimeMillis() / 1000, UnigramChatSettings.integer("MessageHistoryRetention"), limitBytes());
                if (next.entries.size() != archive.entries.size()) {
                    if (!active(account, owner, epoch)) throw new IllegalStateException();
                    write(owner, next, false);
                    archive = next;
                }
                String needle = query.toLowerCase(java.util.Locale.ROOT);
                int skipped = 0;
                for (int i = archive.entries.size() - 1; i >= 0 && result.size() < 50; i--) {
                    UnigramHistoryArchive.Entry entry = archive.entries.get(i);
                    if ((entry.dialogId != dialogId && (mergedDialogId == 0 || entry.dialogId != mergedDialogId))
                            || entry.kind != kind || topicId != 0 && entry.topicId != topicId
                            || messageId != 0 && entry.messageId != messageId) continue;
                    TLRPC.Message message = deserialize(entry, owner);
                    if (message == null || !(message.message == null ? "" : message.message).toLowerCase(java.util.Locale.ROOT).contains(needle)) continue;
                    if (skipped++ < offset) continue;
                    result.add(entry);
                }
            } catch (Exception ignored) {
                result = null;
            }
            ArrayList<UnigramHistoryArchive.Entry> delivered = result;
            AndroidUtilities.runOnUIThread(() -> callback.accept(active(account, owner, epoch) ? delivered : null));
        });
    }

    public static TLRPC.Message deserialize(UnigramHistoryArchive.Entry entry, long owner) {
        SerializedData data = new SerializedData(entry.message);
        try {
            TLRPC.Message message = TLRPC.Message.TLdeserialize(data, data.readInt32(true), true);
            message.readAttachPath(data, owner);
            message.dialog_id = entry.dialogId;
            return message;
        } catch (Exception ignored) {
            return null;
        } finally {
            data.cleanup();
        }
    }

    public static boolean active(int account, long owner, int epoch) {
        return owner > 0 && EPOCHS.get(account) == epoch && UserConfig.getInstance(account).getClientUserId() == owner
                && UserConfig.getInstance(account).isClientActivated();
    }

    private static AtomicFile file(long owner) {
        return new AtomicFile(new File(ApplicationLoader.applicationContext.getNoBackupFilesDir(),
                "nx-history-" + owner + ".db"));
    }

    private static SecretKey key(long owner, boolean create) throws Exception {
        String id = "history_" + owner;
        String encoded = UnigramSecretStore.get(ApplicationLoader.applicationContext, id);
        if (encoded == null) {
            if (!create) throw new IllegalStateException("History key missing");
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            encoded = Base64.encodeToString(bytes, Base64.NO_WRAP);
            UnigramSecretStore.put(ApplicationLoader.applicationContext, id, encoded);
        }
        byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
        if (bytes.length != 32) throw new IllegalStateException("Invalid history key");
        return new SecretKeySpec(bytes, "AES");
    }

    private static UnigramHistoryArchive load(long owner) throws Exception {
        UnigramHistoryArchive archive = ARCHIVES.get(owner);
        if (archive != null) return archive;
        AtomicFile file = file(owner);
        try (java.io.FileInputStream input = file.openRead()) {
            if (input.getChannel().size() > UnigramHistoryArchive.MAX_BYTES + 64) throw new IllegalStateException();
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > UnigramHistoryArchive.MAX_BYTES + 64) throw new IllegalStateException();
                bytes.write(buffer, 0, count);
            }
            archive = UnigramHistoryArchive.open(bytes.toByteArray(), owner, key(owner, false));
        } catch (FileNotFoundException error) {
            if (file.getBaseFile().exists() || new File(file.getBaseFile().getPath() + ".bak").exists()) throw error;
            archive = new UnigramHistoryArchive();
        }
        ARCHIVES.put(owner, archive);
        ARCHIVE_REVISIONS.put(owner, ++revisionSerial);
        return archive;
    }

    private static void mutate(int account, long owner, int epoch, Consumer<UnigramHistoryArchive> mutation, Consumer<Boolean> callback) {
        boolean success = false;
        try {
            if (!active(account, owner, epoch)) throw new IllegalStateException();
            UnigramHistoryArchive archive = load(owner);
            UnigramHistoryArchive next = new UnigramHistoryArchive();
            next.entries.addAll(archive.entries);
            mutation.accept(next);
            next.prune(System.currentTimeMillis() / 1000, UnigramChatSettings.integer("MessageHistoryRetention"), limitBytes());
            if (!active(account, owner, epoch)) throw new IllegalStateException();
            write(owner, next, true);
            success = true;
        } catch (Exception ignored) {
            FileLog.e("Unigram encrypted message history is unavailable");
        }
        boolean delivered = success;
        changed(account, owner, epoch);
        if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.accept(active(account, owner, epoch) && delivered));
    }

    private static void write(long owner, UnigramHistoryArchive archive, boolean createKey) throws Exception {
        byte[] blob = archive.seal(owner, key(owner, createKey));
        AtomicFile file = file(owner);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(blob);
            file.finishWrite(output);
        } catch (Exception error) {
            if (output != null) file.failWrite(output);
            throw error;
        }
        ARCHIVES.put(owner, archive);
        ARCHIVE_REVISIONS.put(owner, ++revisionSerial);
    }

    public static void logout(int account, long owner) {
        EPOCHS.incrementAndGet(account);
        QUEUE.postRunnable(() -> {
            ARCHIVES.remove(owner);
            ARCHIVE_REVISIONS.remove(owner);
            file(owner).delete();
            try {
                UnigramSecretStore.delete(ApplicationLoader.applicationContext, "history_" + owner);
            } catch (Exception ignored) {
                FileLog.e("Unigram could not clear a history key");
            }
        });
    }

    public static void reset(int account, Consumer<Boolean> callback) {
        int epoch = EPOCHS.get(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        QUEUE.postRunnable(() -> {
            boolean success = false;
            try {
                if (!active(account, owner, epoch)) throw new IllegalStateException();
                ARCHIVES.remove(owner);
                ARCHIVE_REVISIONS.remove(owner);
                file(owner).delete();
                UnigramSecretStore.delete(ApplicationLoader.applicationContext, "history_" + owner);
                success = !file(owner).getBaseFile().exists();
            } catch (Exception ignored) {
                FileLog.e("Unigram could not reset message history");
            }
            boolean result = success;
            if (success) changed(account, owner, epoch);
            AndroidUtilities.runOnUIThread(() -> callback.accept(active(account, owner, epoch) && result));
        });
    }
}
