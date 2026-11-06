package org.unigram.android.settings;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;
import org.unigram.shared.contracts.UnigramSyncClient;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

final class UnigramSyncWire {
    static String historyChat(JSONObject config, String peer) throws Exception {
        if (!peer.matches("(user|chat|channel):[1-9][0-9]{0,14}")) throw failed();
        byte[] root = unb64(config.getString("root_key"));
        try {
            if (root.length != 32) throw failed();
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(root, "HmacSHA256"));
            byte[] name = new UnigramSyncClient.Writer("NX-HISTORY-CHAT\0v1\0").field(config.getString("user_id"))
                    .flag(config.getBoolean("test")).field(peer).finish();
            return hex(mac.doFinal(name)).substring(0, 32);
        } finally { Arrays.fill(root, (byte)0); }
    }

    static byte[] historyBytes(JSONObject manifest) throws Exception {
        UnigramSyncClient.Writer writer = new UnigramSyncClient.Writer("NX-SYNC-HISTORY\0v1\0");
        for (String key : new String[]{"profile_id", "device_id", "generation", "operation_id", "chat_id"}) {
            if (!UnigramSyncClient.validId(manifest.getString(key))) throw failed();
            writer.field(manifest.getString(key));
        }
        for (String key : new String[]{"expected_revision", "sequence", "key_epoch", "mode_epoch"}) writer.counter(number(manifest, key));
        if (!manifest.getString("cipher_mode").equals("e2ee")) throw failed();
        writer.field("e2ee");
        JSONArray parts = manifest.getJSONArray("parts");
        if (parts.length() < 1 || parts.length() > 1024) throw failed();
        writer.count(parts.length());
        long total = 0;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.getJSONObject(i);
            long size = number(part, "size"); String hash = part.getString("sha256");
            if (size < 40 || size > 1048576 || !hash.matches("[0-9a-f]{64}")) throw failed();
            total += size; if (total > 512 * 1048576L) throw failed();
            byte[] digest = new byte[32];
            for (int j = 0; j < 32; j++) digest[j] = (byte)Integer.parseInt(hash.substring(j*2, j*2+2), 16);
            writer.counter(size).raw(digest);
        }
        return writer.finish();
    }

    static byte[] historyAAD(JSONObject manifest, int index) throws Exception {
        UnigramSyncClient.Writer writer = new UnigramSyncClient.Writer("NX-SYNC-HISTORY-DATA\0v1\0");
        for (String key : new String[]{"profile_id", "device_id", "generation", "operation_id", "chat_id"}) writer.field(manifest.getString(key));
        for (String key : new String[]{"sequence", "key_epoch", "mode_epoch"}) writer.counter(number(manifest, key));
        return writer.counter(index).finish();
    }

    static void verifyHistory(JSONObject config, JSONObject manifest, JSONObject head, String chat, Map<String, byte[]> writers) throws Exception {
        String device = head.getString("device_id");
        long revision = number(head, "revision"), sequence = number(head, "sequence");
        byte[] bytes = historyBytes(manifest);
        if (revision < 1 || sequence < 1 || !writers.containsKey(device)
                || !device.equals(manifest.getString("device_id")) || !chat.equals(manifest.getString("chat_id"))
                || !config.getString("profile_id").equals(manifest.getString("profile_id"))
                || !config.getString("generation").equals(manifest.getString("generation"))
                || number(manifest, "expected_revision") != revision - 1 || number(manifest, "sequence") != sequence
                || number(config, "key_epoch") != number(manifest, "key_epoch") || number(config, "mode_epoch") != number(manifest, "mode_epoch")
                || !hex(UnigramSyncCrypto.hash(bytes)).equals(head.getString("sha256"))
                || !UnigramSyncCrypto.verify(writers.get(device), bytes, unb64(manifest.getString("signature")))) throw failed();
    }
    static String b64(byte[] bytes) { return Base64.encodeToString(bytes, Base64.NO_WRAP); }
    static byte[] unb64(String value) throws IOException {
        try {
            byte[] bytes = Base64.decode(value, Base64.NO_WRAP);
            if (!b64(bytes).equals(value)) throw failed();
            return bytes;
        } catch (IllegalArgumentException invalid) { throw failed(); }
    }
    static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder();
        for (byte b : bytes) value.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return value.toString();
    }
    static String id() throws IOException { return hex(UnigramSyncCrypto.random(16)); }
    static String token() throws IOException { return Base64.encodeToString(UnigramSyncCrypto.random(32), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING); }
    static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    static long number(JSONObject value, String key) throws Exception {
        Object raw = value.get(key);
        if (!(raw instanceof String) || !((String)raw).matches("0|[1-9][0-9]{0,18}")) throw failed();
        return Long.parseLong((String)raw);
    }
    static String code(String prefix, JSONObject value) {
        return prefix + Base64.encodeToString(utf8(value.toString()), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }
    static JSONObject code(String prefix, String value) throws Exception {
        if (value == null || value.length() > 32768 || !value.startsWith(prefix)) throw failed();
        String raw = value.substring(prefix.length()).trim();
        JSONObject result = new JSONObject(new String(Base64.decode(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING), StandardCharsets.UTF_8));
        if (result.getInt("version") != 1) throw failed();
        return result;
    }
    static String accountScope(UnigramSettingsFile.Account account) throws IOException {
        try { return hex(java.security.MessageDigest.getInstance("SHA-256").digest(utf8(account.userId + (account.test ? ":test" : ":production")))).substring(0, 32); }
        catch (java.security.NoSuchAlgorithmException unavailable) { throw new IOException(unavailable); }
    }
    static UnigramSettingsFile.Account account(JSONObject config) throws Exception {
        return new UnigramSettingsFile.Account(number(config, "user_id"), config.getBoolean("test"));
    }
    static void bind(JSONObject config, UnigramSettingsFile.Account account) throws Exception {
        config.put("user_id", Long.toString(account.userId)).put("test", account.test);
    }
    static byte[] sign(JSONObject config, String key, byte[] message) throws Exception {
        byte[] seed = unb64(config.getString(key));
        try { return UnigramSyncCrypto.sign(seed, message); }
        finally { Arrays.fill(seed, (byte)0); }
    }
    static byte[] crypt(JSONObject config, String key, int context, byte[] aad, byte[] input, boolean seal) throws Exception {
        byte[] root = unb64(config.getString(key));
        try { return seal ? UnigramSyncCrypto.seal(root, context, aad, input) : UnigramSyncCrypto.open(root, context, aad, input); }
        catch (IOException invalid) { throw failed(); }
        finally { Arrays.fill(root, (byte)0); }
    }
    static JSONObject keys(UnigramSettingsFile.Account account) throws Exception {
        JSONObject config = new JSONObject(); bind(config, account);
        config.put("version", 1).put("device_id", id()).put("device_seed", b64(UnigramSyncCrypto.random(32)))
                .put("local_key", b64(UnigramSyncCrypto.random(32))).put("token", token()).put("enabled", false);
        byte[] seed = unb64(config.getString("device_seed"));
        try { config.put("device_public_key", b64(UnigramSyncCrypto.publicKey(seed))); }
        finally { Arrays.fill(seed, (byte)0); }
        return config;
    }
    static byte[] controlBytes(JSONObject control) throws Exception {
        UnigramSyncClient.Writer w = new UnigramSyncClient.Writer("NX-SYNC-CONTROL\0v1\0");
        w.field(control.getString("profile_id")).field(control.getString("generation")).field(control.getString("operation_id"))
                .counter(number(control, "expected_revision")).counter(number(control, "key_epoch")).counter(number(control, "mode_epoch"))
                .field(control.getString("cipher_mode")).field(control.getString("owner_device_id"))
                .field(unb64(control.getString("owner_public_key"))).flag(control.getBoolean("closed"));
        JSONArray members = control.getJSONArray("members");
        if (members.length() < 1 || members.length() > 64) throw failed();
        Map<String, JSONObject> sorted = new TreeMap<>();
        for (int i = 0; i < members.length(); i++) {
            JSONObject member = members.getJSONObject(i);
            String id = member.getString("device_id");
            if (!UnigramSyncClient.validId(id) || sorted.put(id, member) != null || unb64(member.getString("public_key")).length != 32
                    || !("reader".equals(member.getString("role")) || "writer".equals(member.getString("role")))) throw failed();
        }
        w.count(sorted.size());
        for (Map.Entry<String, JSONObject> entry : sorted.entrySet()) {
            w.field(entry.getKey()).field(unb64(entry.getValue().getString("public_key"))).field(entry.getValue().getString("role"));
        }
        return w.finish();
    }
    static Map<String, byte[]> verifyControl(JSONObject config, JSONObject control, long revision) throws Exception {
        return verifyControl(config, control, revision, false);
    }
    static Map<String, byte[]> verifyControl(JSONObject config, JSONObject control, long revision, boolean allowNewModeEpoch) throws Exception {
        long before = number(config, "mode_epoch"), after = number(control, "mode_epoch");
        if (!config.getString("profile_id").equals(control.getString("profile_id"))
                || !config.getString("generation").equals(control.getString("generation"))
                || !UnigramSyncClient.validId(control.getString("operation_id"))
                || number(control, "expected_revision") == Long.MAX_VALUE || number(control, "expected_revision") + 1 != revision
                || !"e2ee".equals(control.getString("cipher_mode")) || control.getBoolean("closed")
                || number(control, "key_epoch") != number(config, "key_epoch") || after < before || (!allowNewModeEpoch && after != before)
                || !config.getString("owner_public_key").equals(control.getString("owner_public_key"))
                || !UnigramSyncCrypto.verify(unb64(config.getString("owner_public_key")), controlBytes(control), unb64(control.getString("signature")))) throw failed();
        Map<String, byte[]> result = new TreeMap<>();
        JSONArray members = control.getJSONArray("members");
        for (int i = 0; i < members.length(); ++i) {
            JSONObject member = members.getJSONObject(i);
            if ("writer".equals(member.getString("role"))) result.put(member.getString("device_id"), unb64(member.getString("public_key")));
        }
        if (!Arrays.equals(result.get(config.getString("device_id")), unb64(config.getString("device_public_key")))) throw failed();
        return result;
    }
    static JSONObject initialControl(JSONObject config) throws Exception {
        JSONObject member = new JSONObject().put("device_id", config.getString("device_id"))
                .put("public_key", config.getString("device_public_key")).put("role", "writer");
        JSONObject control = new JSONObject().put("profile_id", config.getString("profile_id"))
                .put("generation", config.getString("generation")).put("operation_id", config.getString("bootstrap_operation"))
                .put("expected_revision", "0").put("key_epoch", "1").put("mode_epoch", "1").put("cipher_mode", "e2ee")
                .put("owner_device_id", config.getString("device_id")).put("owner_public_key", config.getString("owner_public_key"))
                .put("members", new JSONArray().put(member)).put("closed", false);
        return control.put("signature", b64(sign(config, "owner_seed", controlBytes(control))));
    }
    static JSONObject bootstrap(JSONObject config) throws Exception {
        JSONObject control = initialControl(config);
        byte[] signed = new UnigramSyncClient.Writer("NX-SYNC-BOOTSTRAP\0v1\0").field(config.getString("ticket"))
                .field(config.getString("token")).raw(UnigramSyncCrypto.hash(controlBytes(control))).finish();
        return new JSONObject().put("ticket", config.getString("ticket")).put("token", config.getString("token"))
                .put("control", control).put("signature", b64(sign(config, "device_seed", signed)));
    }
    static JSONObject envelope(JSONObject config, byte[] plaintext, long revision, long sequence) throws Exception {
        String profile = config.getString("profile_id"), device = config.getString("device_id"), generation = config.getString("generation"), operation = id();
        long keyEpoch = number(config, "key_epoch"), modeEpoch = number(config, "mode_epoch");
        byte[] payload = crypt(config, "root_key", 1, UnigramSyncClient.dataAAD(profile, device, generation, sequence, keyEpoch, modeEpoch), plaintext, true);
        try {
            byte[] signature = sign(config, "device_seed", UnigramSyncClient.envelopeBytes(profile, device, generation, operation, revision, sequence, keyEpoch, modeEpoch, payload));
            return new JSONObject().put("profile_id", profile).put("device_id", device).put("generation", generation).put("operation_id", operation)
                    .put("expected_revision", Long.toString(revision)).put("sequence", Long.toString(sequence)).put("key_epoch", Long.toString(keyEpoch))
                    .put("mode_epoch", Long.toString(modeEpoch)).put("cipher_mode", "e2ee").put("payload", b64(payload)).put("signature", b64(signature));
        } finally { Arrays.fill(payload, (byte)0); }
    }
    static Map<String, UnigramSyncClient.Entry> open(JSONObject config, JSONObject envelope, JSONObject head, Map<String, byte[]> writers) throws Exception {
        String device = head.getString("device_id"), profile = config.getString("profile_id"), generation = config.getString("generation");
        long revision = number(head, "revision"), sequence = number(head, "sequence"), keyEpoch = number(config, "key_epoch"), modeEpoch = number(config, "mode_epoch");
        if (!device.equals(envelope.getString("device_id")) || !profile.equals(envelope.getString("profile_id")) || !generation.equals(envelope.getString("generation"))
                || number(envelope, "sequence") != sequence || number(envelope, "expected_revision") != revision - 1
                || number(envelope, "key_epoch") != keyEpoch || number(envelope, "mode_epoch") != modeEpoch
                || !"e2ee".equals(envelope.getString("cipher_mode")) || !UnigramSyncClient.validId(envelope.getString("operation_id"))) throw failed();
        byte[] payload = unb64(envelope.getString("payload"));
        if (payload.length > UnigramSyncClient.MAX_BYTES || !hex(UnigramSyncCrypto.hash(payload)).equals(head.getString("sha256"))
                || !UnigramSyncCrypto.verify(writers.get(device), UnigramSyncClient.envelopeBytes(profile, device, generation, envelope.getString("operation_id"),
                    revision - 1, sequence, keyEpoch, modeEpoch, payload), unb64(envelope.getString("signature")))) throw failed();
        byte[] plaintext = crypt(config, "root_key", 1, UnigramSyncClient.dataAAD(profile, device, generation, sequence, keyEpoch, modeEpoch), payload, false);
        try {
            Map<String, UnigramSyncClient.Entry> entries = UnigramSyncClient.decode(plaintext, account(config));
            for (UnigramSyncClient.Entry entry : entries.values()) if (!device.equals(entry.writer)) throw failed();
            return entries;
        } finally { Arrays.fill(plaintext, (byte)0); }
    }
    static final class InvalidData extends IOException {
        InvalidData() { super("Sync identity or data is invalid"); }
    }
    static IOException failed() { return new InvalidData(); }
    private UnigramSyncWire() { }
}
