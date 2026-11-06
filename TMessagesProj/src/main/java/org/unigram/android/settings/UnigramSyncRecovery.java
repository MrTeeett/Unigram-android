package org.unigram.android.settings;

import org.json.JSONArray;
import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSyncClient;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class UnigramSyncRecovery {
    private UnigramSyncRecovery() { }

    private static void checkRemote(JSONObject remote, UnigramSettingsFile.Account account) throws Exception {
        if (remote.getInt("version") != 1 || !UnigramSyncWire.accountScope(account).equals(remote.getString("account_scope"))
                || !UnigramSyncClient.validId(remote.getString("generation")) || !remote.getString("pin").matches("[0-9a-f]{64}")
                || UnigramSyncWire.unb64(remote.getString("wrapping_key")).length != 32) throw UnigramSyncWire.failed();
    }

    private static byte[] aad(JSONObject copy) throws Exception {
        UnigramSyncClient.Writer writer = new UnigramSyncClient.Writer("NX-ROOT-RECOVERY-BOX\0v1\0");
        for (String key : new String[]{"account_scope", "profile_id", "generation"}) {
            if (!UnigramSyncClient.validId(copy.getString(key))) throw UnigramSyncWire.failed();
            writer.field(copy.getString(key));
        }
        return writer.counter(UnigramSyncWire.number(copy, "key_epoch")).field(UnigramSyncWire.unb64(copy.getString("owner_public_key"))).finish();
    }

    private static void checkKeys(JSONObject config) throws Exception {
        byte[] seed = UnigramSyncWire.unb64(config.getString("owner_seed")), root = UnigramSyncWire.unb64(config.getString("root_key"));
        try {
            if (seed.length != 32 || root.length != 32 || !Arrays.equals(UnigramSyncCrypto.publicKey(seed), UnigramSyncWire.unb64(config.getString("owner_public_key")))) throw UnigramSyncWire.failed();
        } finally { Arrays.fill(seed, (byte)0); Arrays.fill(root, (byte)0); }
    }

    static JSONObject backup(JSONObject config, UnigramSettingsFile.Account account, JSONObject remote) throws Exception {
        checkRemote(remote, account);
        if (config == null || !config.optBoolean("connected") || config.optBoolean("access_revoked")
                || !config.getString("generation").equals(remote.getString("generation"))) return null;
        if (!UnigramSyncWire.account(config).matches(account)) throw UnigramSyncWire.failed();
        checkKeys(config);
        JSONObject copy = new JSONObject().put("version", 1).put("account_scope", remote.getString("account_scope"));
        JSONObject share = new JSONObject().put("version", 1); UnigramSyncWire.bind(share, account);
        for (String key : new String[]{"profile_id", "generation", "key_epoch", "owner_public_key"}) {
            copy.put(key, config.get(key)); share.put(key, config.get(key));
        }
        for (String key : new String[]{"root_key", "owner_seed", "mode_epoch"}) share.put(key, config.get(key));
        byte[] plaintext = UnigramSyncWire.utf8(share.toString());
        try { copy.put("box", UnigramSyncWire.b64(UnigramSyncWire.crypt(remote, "wrapping_key", 2, aad(copy), plaintext, true))); }
        finally { Arrays.fill(plaintext, (byte)0); }
        JSONObject proof = new JSONObject();
        for (String key : new String[]{"profile_id", "generation", "device_id", "token"}) proof.put(key, config.get(key));
        return new JSONObject().put("account_scope", remote.getString("account_scope")).put("backup", copy).put("proof", proof);
    }

    static final class Enrollment {
        final JSONObject config, request;
        Enrollment(JSONObject config, JSONObject request) { this.config = config; this.request = request; }
    }

    static Enrollment enroll(JSONObject config, UnigramSettingsFile.Account account, JSONObject remote) throws Exception {
        checkRemote(remote, account);
        JSONObject copy = remote.getJSONObject("backup");
        if (copy.getInt("version") != 1 || !copy.getString("account_scope").equals(remote.getString("account_scope"))
                || !copy.getString("generation").equals(remote.getString("generation"))) throw UnigramSyncWire.failed();
        byte[] plaintext = UnigramSyncWire.crypt(remote, "wrapping_key", 2, aad(copy), UnigramSyncWire.unb64(copy.getString("box")), false);
        JSONObject share;
        try { share = new JSONObject(new String(plaintext, StandardCharsets.UTF_8)); }
        finally { Arrays.fill(plaintext, (byte)0); }
        if (share.getInt("version") != 1 || !UnigramSyncWire.account(share).matches(account)) throw UnigramSyncWire.failed();
        for (String key : new String[]{"profile_id", "generation", "key_epoch", "owner_public_key"}) {
            if (!share.getString(key).equals(copy.getString(key))) throw UnigramSyncWire.failed();
        }
        checkKeys(share);
        if (config != null && config.optBoolean("connected")) throw UnigramSyncWire.failed();
        if (config == null || !config.has("recovery_control") || !config.optString("profile_id").equals(copy.getString("profile_id"))
                || !config.optString("generation").equals(copy.getString("generation"))) {
            JSONObject administration = config == null ? null : config.optJSONObject("administration");
            config = UnigramSyncWire.keys(account);
            if (administration != null) config.put("administration", administration).put("administration_dirty", true);
        }
        for (String key : new String[]{"profile_id", "generation", "key_epoch", "owner_public_key", "root_key", "owner_seed", "mode_epoch"}) config.put(key, share.get(key));
        JSONObject state = remote.getJSONObject("state"), control = new JSONObject(state.getJSONObject("control").toString());
        long revision = UnigramSyncWire.number(state, "revision");
        JSONObject verifier = new JSONObject(config.toString()).put("device_id", control.getString("owner_device_id"));
        JSONArray members = control.getJSONArray("members");
        for (int i = 0; i < members.length(); i++) {
            JSONObject member = members.getJSONObject(i);
            if (member.getString("device_id").equals(verifier.getString("device_id"))) verifier.put("device_public_key", member.getString("public_key"));
        }
        if (UnigramSyncWire.verifyControl(verifier, control, revision, true).isEmpty() || revision == Long.MAX_VALUE) throw UnigramSyncWire.failed();
        config.put("mode_epoch", control.getString("mode_epoch"));
        JSONObject pending = config.optJSONObject("recovery_control");
        boolean enrolled = false;
        for (int i = 0; i < members.length(); i++) {
            JSONObject member = members.getJSONObject(i);
            if (!member.getString("device_id").equals(config.getString("device_id"))) continue;
            if (pending == null || !member.getString("public_key").equals(config.getString("device_public_key"))
                    || !"writer".equals(member.getString("role"))) throw UnigramSyncWire.failed();
            enrolled = true;
        }
        if (!enrolled) {
            members.put(new JSONObject().put("device_id", config.getString("device_id"))
                    .put("public_key", config.getString("device_public_key")).put("role", "writer"));
            control.put("members", members).put("operation_id", UnigramSyncWire.id()).put("expected_revision", Long.toString(revision));
            control.remove("new_owner_signature");
            control.put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "owner_seed", UnigramSyncWire.controlBytes(control))));
        }
        config.put("recovery_control", control);
        JSONObject request = new JSONObject().put("account_scope", remote.getString("account_scope")).put("control", control)
                .put("device_id", config.getString("device_id")).put("token", config.getString("token"));
        return new Enrollment(config, request);
    }
}
