package org.unigram.android.history;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.tgnet.OutputSerializedData;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;

/** Portable, bounded chat pages. Encryption and server authorization belong to sync. */
public final class UnigramHistoryTransfer {
    public static final int PART_BYTES = 768 * 1024;

    public static String peer(TLGen_Peer value) {
        if (value == null) throw new IllegalArgumentException("Missing history peer");
        return value.user_id > 0 ? "user:" + value.user_id
                : value.chat_id > 0 ? "chat:" + value.chat_id
                : value.channel_id > 0 ? "channel:" + value.channel_id : "";
    }

    public static String chatPeer(long dialog, TLRPC.Message message) {
        return dialog > 0 ? "user:" + dialog : (message.peer_id.channel_id > 0 ? "channel:" : "chat:") + (-dialog);
    }

    // The current network TL is shared by both clients. Strip Android's local
    // attach-path tail; older cached message constructors are normalized below.
    private static byte[] networkMessage(TLRPC.Message source) {
        if (source.getClass() == TLRPC.TL_message.class) {
            SerializedData output = new SerializedData();
            byte[] local;
            try { source.serializeToStream(output); local = output.toByteArray(); }
            finally { output.cleanup(); }
            SerializedData input = new SerializedData(local);
            try {
                TLRPC.Message.TLdeserialize(input, input.readInt32(true), true);
                return Arrays.copyOf(local, input.getPosition());
            } finally { input.cleanup(); Arrays.fill(local, (byte)0); }
        }
        TLRPC.TL_message message = new TLRPC.TL_message() {
            @Override protected void writeAttachPath(OutputSerializedData stream) {}
        };
        message.id = source.id; message.peer_id = source.peer_id;
        message.saved_peer_id = source.saved_peer_id; if (message.saved_peer_id != null) message.flags |= 1 << 28;
        message.date = source.date; message.message = source.message == null ? "" : source.message;
        message.out = source.out; message.post = source.post;
        message.noforwards = source.noforwards; message.invert_media = source.invert_media;
        message.from_id = source.from_id; if (message.from_id != null) message.flags |= 1 << 8;
        message.fwd_from = source.fwd_from; if (message.fwd_from != null) message.flags |= 1 << 2;
        message.via_bot_id = source.via_bot_id; if (message.via_bot_id != 0) message.flags |= 1 << 11;
        message.reply_to = source.reply_to; if (message.reply_to != null) message.flags |= 1 << 3;
        message.media = source.media; if (message.media != null) message.flags |= 1 << 9;
        message.entities = source.entities; if (!message.entities.isEmpty()) message.flags |= 1 << 7;
        message.post_author = source.post_author; if (message.post_author != null) message.flags |= 1 << 16;
        message.grouped_id = source.grouped_id; if (message.grouped_id != 0) message.flags |= 1 << 17;
        SerializedData data = new SerializedData();
        try { message.serializeToStream(data); return data.toByteArray(); }
        finally { data.cleanup(); }
    }

    private static JSONObject root(long owner, boolean test, String peer, JSONArray records) throws Exception {
        return new JSONObject().put("version", 1).put("user_id", Long.toString(owner))
                .put("test", test).put("peer", peer).put("records", records);
    }

    public static ArrayList<byte[]> encode(long owner, boolean test, String peer,
            ArrayList<UnigramHistoryArchive.Entry> entries) throws Exception {
        entries.sort(Comparator.comparingInt(entry -> entry.messageId));
        ArrayList<byte[]> parts = new ArrayList<>();
        JSONArray records = new JSONArray();
        int size = root(owner, test, peer, records).toString().getBytes(StandardCharsets.UTF_8).length;
        for (UnigramHistoryArchive.Entry entry : entries) {
            TLRPC.Message message = UnigramMessageHistory.deserialize(entry, owner);
            if (message == null || !peer.equals(chatPeer(entry.dialogId, message))) throw new IllegalArgumentException("Invalid history message");
            // Android caches incoming DM peer_id as the recipient on some paths;
            // Desktop network histories address the actual conversation peer.
            TLGen_Peer conversation = entry.dialogId > 0 ? new TLGen_Peer_peerUser()
                    : message.peer_id.channel_id > 0 ? new TLGen_Peer_peerChannel() : new TLGen_Peer_peerChat();
            if (entry.dialogId > 0) conversation.user_id = entry.dialogId;
            else if (message.peer_id.channel_id > 0) conversation.channel_id = -entry.dialogId;
            else conversation.chat_id = -entry.dialogId;
            message.peer_id = conversation;
            byte[] payload = networkMessage(message);
            if (payload.length > UnigramHistoryArchive.MAX_MESSAGE_BYTES) throw new IllegalArgumentException("History message too large");
            JSONObject record = new JSONObject().put("id", entry.messageId).put("topic", entry.topicId)
                    .put("saved_at", Long.toString(entry.savedAt))
                    .put("payload", android.util.Base64.encodeToString(payload, android.util.Base64.NO_WRAP));
            Arrays.fill(payload, (byte)0);
            int bytes = record.toString().getBytes(StandardCharsets.UTF_8).length + 1;
            if (size + bytes > PART_BYTES && records.length() != 0) {
                parts.add(root(owner, test, peer, records).toString().getBytes(StandardCharsets.UTF_8));
                records = new JSONArray(); size = root(owner, test, peer, records).toString().getBytes(StandardCharsets.UTF_8).length;
            }
            if (size + bytes > PART_BYTES) throw new IllegalArgumentException("History message too large");
            records.put(record); size += bytes;
        }
        parts.add(root(owner, test, peer, records).toString().getBytes(StandardCharsets.UTF_8));
        return parts;
    }

    public static ArrayList<UnigramHistoryArchive.Entry> decode(int account, long owner, boolean test,
            long dialog, String peer, byte[] bytes) throws Exception {
        if (bytes.length > PART_BYTES) throw new IllegalArgumentException("History page too large");
        JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        if (root.getInt("version") != 1 || !root.getString("user_id").equals(Long.toString(owner))
                || root.getBoolean("test") != test || !root.getString("peer").equals(peer)) throw new IllegalArgumentException("Wrong history account/chat");
        JSONArray records = root.getJSONArray("records");
        if (records.length() > UnigramHistoryArchive.MAX_RECORDS) throw new IllegalArgumentException("History page too large");
        ArrayList<UnigramHistoryArchive.Entry> result = new ArrayList<>();
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.getJSONObject(i);
            String encoded = record.getString("payload");
            byte[] payload = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP);
            if (payload.length > UnigramHistoryArchive.MAX_MESSAGE_BYTES || !encoded.equals(android.util.Base64.encodeToString(payload, android.util.Base64.NO_WRAP))) throw new IllegalArgumentException("Invalid history payload");
            SerializedData data = new SerializedData(payload);
            TLRPC.Message message;
            try {
                message = TLRPC.Message.TLdeserialize(data, data.readInt32(true), true);
                if (data.remaining() != 0 || !UnigramMessageHistory.eligible(message, dialog)
                        || message.id != record.getInt("id") || !peer.equals(peer(message.peer_id))
                        || (message.peer_id.channel_id > 0 && (record.getLong("topic") < 0 || record.getLong("topic") > Integer.MAX_VALUE))
                        || !seen.add(message.id)) throw new IllegalArgumentException("Invalid history message");
            } finally { data.cleanup(); }
            String timestamp = record.getString("saved_at");
            if (!timestamp.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("Invalid history time");
            long savedAt = Long.parseLong(timestamp);
            if (savedAt > System.currentTimeMillis() / 1000 + 86400) throw new IllegalArgumentException("Invalid history time");
            if (UnigramHistoryArchive.saveDeleted(org.unigram.android.settings.UnigramChatSettings.bool("EnableSaveDeletedMessages"),
                    org.unigram.android.settings.UnigramChatSettings.integer("SaveDeletedMessagesMode"), message.out)) {
                result.add(new UnigramHistoryArchive.Entry(UnigramHistoryArchive.DELETED, dialog, record.getLong("topic"), message.id, savedAt, payload));
            }
            Arrays.fill(payload, (byte)0);
        }
        return result;
    }

    private UnigramHistoryTransfer() {}
}
