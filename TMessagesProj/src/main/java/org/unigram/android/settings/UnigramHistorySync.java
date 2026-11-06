package org.unigram.android.settings;

import org.json.JSONArray;
import org.json.JSONObject;
import org.unigram.android.history.UnigramHistoryTransfer;
import org.unigram.android.history.UnigramMessageHistory;
import org.unigram.shared.contracts.UnigramSyncClient;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Server-only, E2EE snapshots by chat. Only the focused chat is downloaded. */
final class UnigramHistorySync {
    static final class Focus {
        final int slot;
        final long dialog;
        final String peer;
        Focus(int slot, long dialog, String peer) { this.slot = slot; this.dialog = dialog; this.peer = peer; }
    }
    static volatile Focus focus;
    private static final Map<String, Long> EXPORTED_REVISIONS = new LinkedHashMap<>();

    private static String exportKey(JSONObject config, String chat, JSONObject entry) throws Exception {
        return exportKey(config, chat, entry, entry.getString("receive_policy"));
    }

    private static String exportKey(JSONObject config, String chat, JSONObject entry, String policy) throws Exception {
        return config.getString("profile_id") + ":" + config.getString("generation") + ":"
                + config.getString("device_id") + ":" + config.getString("key_epoch") + ":"
                + config.getString("mode_epoch") + ":" + chat + ":"
                + policy + ":" + entry.optString("sent_hash");
    }

    private static void rememberExport(JSONObject config, String chat, JSONObject entry, UnigramMessageHistory.ChatExport exported) throws Exception {
        String key = exportKey(config, chat, entry, exported.policy);
        if (!EXPORTED_REVISIONS.containsKey(key) && EXPORTED_REVISIONS.size() >= 256) {
            EXPORTED_REVISIONS.remove(EXPORTED_REVISIONS.keySet().iterator().next());
        }
        EXPORTED_REVISIONS.put(key, exported.revision);
    }

    private static String path(JSONObject config, String suffix) throws Exception {
        return "/v1/profiles/" + config.getString("profile_id") + "/history/" + suffix;
    }

    private static JSONObject cache(UnigramSyncCheckpoint checkpoint, String chat) throws Exception {
        JSONObject history = checkpoint.metadata.optJSONObject("history");
        if (history == null) { history = new JSONObject(); checkpoint.metadata.put("history", history); }
        JSONObject entry = history.optJSONObject(chat);
        if (entry == null) {
            // Metadata is a bounded cache. Eviction can only cause a safe re-read.
            if (history.length() >= 256) history.remove(history.keys().next());
            entry = new JSONObject().put("cursors", new JSONObject()); history.put(chat, entry);
        }
        entry.put("receive_policy", UnigramChatSettings.integer("MessageHistoryRetention") + ":"
                + UnigramChatSettings.text("MessageHistoryLimitMB") + ":" + UnigramChatSettings.integer("SaveDeletedMessagesMode")
                + ":" + UnigramChatSettings.bool("EnableSaveDeletedMessages"));
        return entry;
    }

    private static JSONArray heads(UnigramSyncHttp http, JSONObject config, String chat, Map<String, byte[]> writers) throws Exception {
        JSONArray result = http.request("GET", path(config, chat + "/heads"), null, null).body.getJSONArray("heads");
        if (result.length() > 64) throw UnigramSyncWire.failed();
        HashSet<String> seen = new HashSet<>();
        for (int i = 0; i < result.length(); i++) {
            String device = result.getJSONObject(i).getString("device_id");
            if (!writers.containsKey(device) || !seen.add(device)) throw UnigramSyncWire.failed();
        }
        return result;
    }

    private static JSONObject manifest(UnigramSyncHttp http, JSONObject config, String chat, JSONObject head, Map<String, byte[]> writers) throws Exception {
        UnigramSyncHttp.Reply reply = http.request("GET", path(config, chat + "/" + head.getString("device_id") + "/manifest"), null, null);
        if (!reply.etag.equals("\"" + head.getString("revision") + "\"")) throw new IOException("History changed during read");
        UnigramSyncWire.verifyHistory(config, reply.body, head, chat, writers);
        return reply.body;
    }

    static void exchange(int slot, JSONObject config, UnigramSyncCheckpoint checkpoint, UnigramSyncHttp http, long generation) throws Exception {
        BooleanSupplier allowed = () -> generation == UnigramServerSync.policyGeneration() && UnigramServerSync.historyEnabled(slot);
        if (!allowed.getAsBoolean()) return;
        UnigramSyncHttp.Reply control = http.request("GET", "/v1/profiles/" + config.getString("profile_id") + "/control", null, null);
        long revision = UnigramSyncWire.number(control.body, "expected_revision") + 1;
        if (!control.etag.equals("\"" + revision + "\"") || revision < UnigramSyncWire.number(checkpoint.metadata, "control_revision")) throw UnigramSyncWire.failed();
        Map<String, byte[]> writers = UnigramSyncWire.verifyControl(config, control.body, revision, true);
        if (UnigramSyncWire.number(control.body, "mode_epoch") != UnigramSyncWire.number(config, "mode_epoch")) {
            UnigramServerSync.adoptModeEpoch(slot, config, UnigramSyncWire.number(control.body, "mode_epoch"), revision, generation);
            return;
        }
        checkpoint.metadata.put("control_revision", Long.toString(revision));
        Map<String, Long> chats = UnigramMessageHistory.serverChats(slot, allowed);
        Focus active = focus;
        if (active != null && active.slot == slot) {
            String chat = UnigramSyncWire.historyChat(config, active.peer);
            JSONObject entry = cache(checkpoint, chat);
            JSONObject cursors = entry.getJSONObject("cursors");
            JSONArray remote = heads(http, config, chat, writers);
            for (int i = 0; i < remote.length(); i++) {
                if (!allowed.getAsBoolean() || focus != active) break;
                JSONObject head = remote.getJSONObject(i);
                String device = head.getString("device_id");
                JSONObject prior = cursors.optJSONObject(device);
                if (prior != null) {
                    long before = UnigramSyncWire.number(prior, "sequence"), after = UnigramSyncWire.number(head, "sequence");
                    if (after < before || after == before && !head.getString("sha256").equals(prior.getString("sha256"))) throw UnigramSyncWire.failed();
                    if (after == before && head.getString("revision").equals(prior.getString("revision"))
                            && entry.getString("receive_policy").equals(prior.optString("policy"))) continue;
                }
                JSONObject snapshot = manifest(http, config, chat, head, writers);
                JSONArray parts = snapshot.getJSONArray("parts");
                boolean complete = true;
                for (int part = 0; part < parts.length(); part++) {
                    if (!allowed.getAsBoolean() || focus != active) { complete = false; break; }
                    JSONObject expected = parts.getJSONObject(part);
                    UnigramSyncHttp.Reply reply = http.request("GET", path(config, chat + "/" + device + "/" + snapshot.getString("operation_id") + "/" + part), null, null);
                    byte[] box = UnigramSyncWire.unb64(reply.body.getString("payload")), plaintext = null;
                    try {
                        if (!reply.etag.equals("\"" + head.getString("revision") + "\"") || box.length != UnigramSyncWire.number(expected, "size")
                                || !UnigramSyncWire.hex(UnigramSyncCrypto.hash(box)).equals(expected.getString("sha256"))) throw UnigramSyncWire.failed();
                        plaintext = UnigramSyncWire.crypt(config, "root_key", 1, UnigramSyncWire.historyAAD(snapshot, part), box, false);
                        if (!allowed.getAsBoolean() || focus != active) { complete = false; break; }
                        UnigramServerSync.requireActive(slot, config);
                        UnigramMessageHistory.importChat(slot, active.dialog, active.peer, config.getBoolean("test"), plaintext,
                                () -> allowed.getAsBoolean() && focus == active);
                    } finally { Arrays.fill(box, (byte)0); if (plaintext != null) Arrays.fill(plaintext, (byte)0); }
                }
                if (complete && allowed.getAsBoolean()) { cursors.put(device, new JSONObject(head.toString()).put("policy", entry.getString("receive_policy"))); checkpoint.save(); }
            }
            // Re-export after imports, retaining local copies and local quotas.
            chats.put(active.peer, active.dialog);
        }
        for (Map.Entry<String, Long> item : chats.entrySet()) {
            if (!allowed.getAsBoolean()) return;
            UnigramServerSync.requireActive(slot, config);
            String chat = UnigramSyncWire.historyChat(config, item.getKey());
            JSONObject entry = cache(checkpoint, chat);
            UnigramMessageHistory.ChatExport exported = UnigramMessageHistory.exportChat(slot, item.getValue(), item.getKey(),
                    config.getBoolean("test"), EXPORTED_REVISIONS.getOrDefault(exportKey(config, chat, entry), 0L),
                    entry.getString("receive_policy"), allowed);
            ArrayList<byte[]> pages = exported.pages;
            if (pages.isEmpty()) continue;
            try {
                UnigramSyncClient.Writer digestWriter = new UnigramSyncClient.Writer("NX-HISTORY-SNAPSHOT\0v1\0").count(pages.size());
                for (byte[] page : pages) digestWriter.raw(UnigramSyncCrypto.hash(page));
                String digest = UnigramSyncWire.hex(UnigramSyncCrypto.hash(digestWriter.finish()));
                if (digest.equals(entry.optString("sent_hash"))) {
                    rememberExport(config, chat, entry, exported);
                    continue;
                }
                JSONArray remote = heads(http, config, chat, writers);
                long current = 0, sequence = 0;
                for (int i = 0; i < remote.length(); i++) {
                    JSONObject head = remote.getJSONObject(i);
                    if (!head.getString("device_id").equals(config.getString("device_id"))) continue;
                    manifest(http, config, chat, head, writers);
                    current = UnigramSyncWire.number(head, "revision"); sequence = UnigramSyncWire.number(head, "sequence");
                }
                if (current == Long.MAX_VALUE || sequence == Long.MAX_VALUE || pages.size() > 1024) throw UnigramSyncWire.failed();
                JSONObject snapshot = new JSONObject().put("profile_id", config.getString("profile_id")).put("device_id", config.getString("device_id"))
                        .put("generation", config.getString("generation")).put("operation_id", UnigramSyncWire.id()).put("chat_id", chat)
                        .put("expected_revision", Long.toString(current)).put("sequence", Long.toString(sequence + 1))
                        .put("key_epoch", config.getString("key_epoch")).put("mode_epoch", config.getString("mode_epoch")).put("cipher_mode", "e2ee");
                JSONArray parts = new JSONArray();
                for (int i = 0; i < pages.size(); i++) {
                    byte[] plain = pages.get(i);
                    byte[] box = UnigramSyncWire.crypt(config, "root_key", 1, UnigramSyncWire.historyAAD(snapshot, i), plain, true);
                    Arrays.fill(plain, (byte)0); pages.set(i, box);
                    parts.put(new JSONObject().put("size", Integer.toString(box.length)).put("sha256", UnigramSyncWire.hex(UnigramSyncCrypto.hash(box))));
                }
                snapshot.put("parts", parts).put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "device_seed", UnigramSyncWire.historyBytes(snapshot))));
                String own = chat + "/" + config.getString("device_id");
                http.request("PUT", path(config, own + "/manifest"), snapshot, null);
                for (int i = 0; i < pages.size(); i++) {
                    if (!allowed.getAsBoolean()) return;
                    http.request("PUT", path(config, own + "/" + snapshot.getString("operation_id") + "/" + i),
                            new JSONObject().put("payload", UnigramSyncWire.b64(pages.get(i))), null);
                }
                if (!allowed.getAsBoolean()) return;
                JSONObject receipt = http.request("POST", path(config, own + "/commit"), snapshot, null).body;
                if (!receipt.getString("operation_id").equals(snapshot.getString("operation_id"))
                        || UnigramSyncWire.number(receipt, "revision") != current + 1) throw UnigramSyncWire.failed();
                entry.put("sent_hash", digest); checkpoint.save();
                rememberExport(config, chat, entry, exported);
            } finally { for (byte[] page : pages) Arrays.fill(page, (byte)0); }
        }
        checkpoint.save();
    }

    private UnigramHistorySync() {}
}
