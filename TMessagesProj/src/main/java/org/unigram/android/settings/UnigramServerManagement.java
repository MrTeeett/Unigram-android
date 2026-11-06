package org.unigram.android.settings;

import android.os.Build;
import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSyncClient;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

final class UnigramServerManagement {
    private UnigramServerManagement() { }
    private static final ConcurrentHashMap<String, String> PUBLIC_CACHE = new ConcurrentHashMap<>();
    private static volatile Operation active;
    static void backgroundChanged() { Operation current = active; if (current != null) current.cancel(); }
    static UnigramSettingsFile.Account account(int slot) {
        try { return UnigramSettingsTransfer.account(slot); } catch (Exception unavailable) { return null; }
    }
    private static boolean accountMatches(UnigramSettingsFile.Account captured, int slot) {
        UnigramSettingsFile.Account current = account(slot);
        return captured != null && current != null && captured.matches(current);
    }
    private static JSONObject readAccount(int slot, UnigramSettingsFile.Account captured) throws Exception {
        JSONObject config = UnigramServerSync.read(slot);
        if (!accountMatches(captured, slot) || config != null && !captured.matches(UnigramSyncWire.account(config))) throw UnigramSyncWire.failed();
        return config;
    }
    static final class Operation {
        UnigramSettingsFile.Account account;
        volatile boolean cancelled;
        volatile UnigramSyncHttp http;
        void cancel() { cancelled = true; UnigramSyncHttp active = http; if (active != null) active.cancel(); }
        void attach(UnigramSyncHttp active) { http = active; UnigramServerSync.transport = active; if (cancelled) active.cancel(); }
    }
    static void clearCache(UnigramSettingsFile.Account captured) {
        try { if (captured != null) PUBLIC_CACHE.remove(UnigramSyncWire.accountScope(captured)); } catch (Exception unavailable) { }
    }
    static void cache(int slot, JSONObject config) {
        try {
            UnigramSettingsFile.Account captured = config.has("version") ? UnigramSyncWire.account(config) : account(slot);
            if (!accountMatches(captured, slot)) return;
            JSONObject info = config.optJSONObject("server_info");
            JSONObject result = info == null ? new JSONObject() : new JSONObject(info.toString());
            result.put("endpoint", config.optString("endpoint")).put("connected", config.optBoolean("connected"))
                    .put("access_revoked", config.optBoolean("access_revoked"));
            PUBLIC_CACHE.put(UnigramSyncWire.accountScope(captured), result.toString());
        } catch (Exception unavailable) { }
    }

    static JSONObject cached(int slot) {
        try {
            String snapshot = PUBLIC_CACHE.get(UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(slot)));
            return snapshot == null ? new JSONObject() : new JSONObject(snapshot);
        } catch (Exception unavailable) { return new JSONObject(); }
    }
    static JSONObject administration(int slot) throws Exception {
        JSONObject config = UnigramServerSync.read(slot);
        JSONObject saved = config == null ? null : config.optJSONObject("administration");
        return saved == null ? new JSONObject() : new JSONObject(saved.toString());
    }
    static JSONObject credential(int slot, UnigramSettingsFile.Account captured) throws Exception {
        JSONObject config = readAccount(slot, captured);
        if (config == null || !config.optBoolean("connected")) throw UnigramSyncWire.failed();
        return new JSONObject().put("profile_id", config.getString("profile_id")).put("generation", config.getString("generation")).put("token", config.getString("token"));
    }
    interface OptionsCallback { void complete(UnigramSyncSetup.Options options); }
    static void loadOptions(int slot, OptionsCallback callback) {
        UnigramSettingsFile.Account account = account(slot);
        UnigramServerSync.WORKER.execute(() -> {
            UnigramSyncSetup.Options options = new UnigramSyncSetup.Options(); options.host = ""; options.tlsHost = ""; options.user = "root";
            try {
                if (!accountMatches(account, slot)) throw UnigramSyncWire.failed();
                JSONObject config = readAccount(slot, account);
                JSONObject saved = config == null ? null : config.optJSONObject("administration");
                UnigramSyncSetup.restoreOptions(options, saved == null ? new JSONObject() : saved);
                JSONObject updates = cached(slot).optJSONObject("updates");
                if (updates != null && updates.optBoolean("known")) {
                    options.autoUpdate = updates.optBoolean("enabled"); options.useDev = "dev".equals(updates.optString("channel"));
                    options.updateHours = Math.max(1, Math.min(720, (int)(updates.optLong("interval_seconds", 86400)/3600)));
                }
                if (!accountMatches(account, slot)) throw UnigramSyncWire.failed();
                UnigramSyncSetup.Options loaded = options;
                AndroidUtilities.runOnUIThread(() -> {
                    if (!accountMatches(account, slot)) { UnigramSyncSetup.wipeOptions(loaded); callback.complete(null); }
                    else callback.complete(loaded);
                });
            } catch (Exception unavailable) {
                UnigramSyncSetup.wipeOptions(options);
                AndroidUtilities.runOnUIThread(() -> callback.complete(null));
            }
        });
    }
    static void remember(int slot, UnigramSettingsFile.Account account, JSONObject saved, UnigramServerSync.Callback callback) {
        final String copy = saved.toString();
        UnigramServerSync.WORKER.execute(() -> {
            UnigramServerSync.Result result;
            try {
                if (!accountMatches(account, slot)) throw UnigramSyncWire.failed();
                JSONObject config = readAccount(slot, account);
                if (config == null) config = UnigramSyncWire.keys(account);
                config.put("administration", new JSONObject(copy)).put("administration_dirty", true); config.remove("administration_opt_out"); config.remove("administration_pending"); UnigramServerSync.save(slot, config);
                result = UnigramServerSync.ok("administration_saved");
            } catch (Exception unavailable) { result = UnigramServerSync.ok("secure_store_failed"); }
            UnigramServerSync.Result delivered = result;
            if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.complete(accountMatches(account, slot) ? delivered : UnigramServerSync.ok("paused")));
        });
    }
    private static Operation work(int slot, Operation operation, UnigramServerSync.Work action, UnigramServerSync.Callback callback) {
        UnigramSettingsFile.Account account = account(slot);
        operation.account = account;
        UnigramServerSync.work(() -> {
            try {
                active = operation;
                if (operation.cancelled || ApplicationLoader.mainInterfacePaused || !accountMatches(account, slot)) return UnigramServerSync.ok("paused");
                return action.run();
            }
            catch (UnigramSyncHttp.HttpFailure failure) {
                if ("account_revoked".equals(failure.code) && accountMatches(account, slot)) {
                    JSONObject config = readAccount(slot, account);
                    if (config != null) { config.put("access_revoked", true).put("enabled", false).put("history_enabled", false); UnigramServerSync.save(slot, config); }
                    UnigramServerSync.policyChanged();
                }
                if ("invitation_expired".equals(failure.code) && accountMatches(account, slot)) {
                    JSONObject config = readAccount(slot, account);
                    if (config != null) { config.remove("account_invitation"); UnigramServerSync.save(slot, config); }
                }
                throw failure;
            } finally { if (active == operation) active = null; operation.http = null; }
        }, result -> { if (!operation.cancelled && callback != null) callback.complete(accountMatches(account, slot) ? result : UnigramServerSync.ok("paused")); });
        return operation;
    }
    static void forget(int slot, UnigramServerSync.Callback callback) {
        Operation operation = new Operation();
        work(slot, operation, () -> { JSONObject config = readAccount(slot, operation.account); if (config != null) { config.remove("administration"); config.remove("administration_pending"); config.put("administration_dirty", false).put("administration_opt_out", true); UnigramServerSync.save(slot, config); } return UnigramServerSync.ok("administration_forgotten"); }, callback);
    }
    private static String label(String value, int max) {
        String clean = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ").trim();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }
    static Operation info(int slot, UnigramServerSync.Callback callback) {
        Operation operation = new Operation();
        return work(slot, operation, () -> {
            JSONObject config = readAccount(slot, operation.account);
            if (config == null || !config.optBoolean("connected")) return UnigramServerSync.ok("not_connected");
            try (UnigramSyncHttp http = new UnigramSyncHttp(config)) {
                operation.attach(http);
                JSONObject device = new JSONObject().put("account_label", label(UserObject.getUserName(UserConfig.getInstance(slot).getCurrentUser()), 64))
                        .put("label", label(Build.MODEL, 32)).put("platform", "android").put("version", label(BuildVars.BUILD_VERSION_STRING, 32));
                try {
                    http.request("POST", UnigramServerSync.path(config, "/server/device"), device, null);
                    JSONObject info = http.request("GET", UnigramServerSync.path(config, "/server"), null, null).body;
                    if (info.getString("version").length() > 64) throw UnigramSyncWire.failed();
                    info.getJSONObject("access"); info.getJSONObject("updates");
                    JSONObject prior = config.optJSONObject("server_info");
                    if (prior == null || !prior.toString().equals(info.toString()) || config.optBoolean("access_revoked")) {
                        config.put("server_info", info); config.remove("access_revoked"); UnigramServerSync.save(slot, config);
                    }
                    if (info.getJSONObject("access").optBoolean("owner") || info.getJSONObject("access").optBoolean("administrator")) {
                        try { exchangeAdministration(slot, config, http); }
                        catch (Exception failed) { return UnigramServerSync.ok("administration_sync_failed"); }
                    }
                    return new UnigramServerSync.Result("server_info", info.toString(), null);
                } catch (UnigramSyncHttp.HttpFailure failure) {
                    if (failure.status == 404) { config.remove("server_info"); UnigramServerSync.save(slot, config); return UnigramServerSync.ok("server_upgrade_required"); }
                    throw failure;
                }
            } finally { UnigramServerSync.transport = null; }
        }, callback);
    }
    private static byte[] administrationAAD(JSONObject packet) throws Exception {
        return new UnigramSyncClient.Writer("NX-SYNC-ADMIN-BOX\0v1\0").field(packet.getString("profile_id")).field(packet.getString("generation"))
                .field(packet.getString("device_id")).field(packet.getString("operation_id"))
                .counter(UnigramSyncWire.number(packet, "expected_revision")).counter(UnigramSyncWire.number(packet, "key_epoch")).finish();
    }
    private static void exchangeAdministration(int slot, JSONObject config, UnigramSyncHttp http) throws Exception {
        JSONObject state = http.request("GET", UnigramServerSync.path(config, "/server/administration"), null, null).body;
        long revision = UnigramSyncWire.number(state, "revision");
        JSONObject remote = state.optJSONObject("packet");
        long previous = config.optLong("administration_revision", 0);
        if (revision < previous) throw UnigramSyncWire.failed();
        boolean publish = config.has("owner_seed") && (config.optBoolean("administration_dirty") || remote == null || config.has("administration_pending"));
        byte[] key = UnigramSyncWire.unb64(config.getString("root_key"));
        try {
            if (publish) {
                JSONObject packet = config.optJSONObject("administration_pending");
                if (packet == null) {
                    if (revision == Long.MAX_VALUE) throw UnigramSyncWire.failed();
                    packet = new JSONObject().put("profile_id", config.getString("profile_id")).put("generation", config.getString("generation"))
                            .put("device_id", config.getString("device_id")).put("operation_id", UnigramSyncWire.id()).put("expected_revision", Long.toString(revision)).put("key_epoch", config.getString("key_epoch"));
                    JSONObject plain = new JSONObject().put("owner_seed", config.getString("owner_seed")); UnigramSyncWire.bind(plain, UnigramSyncWire.account(config));
                    if (config.has("administration")) plain.put("administration", config.getJSONObject("administration"));
                    byte[] bytes = UnigramSyncWire.utf8(plain.toString());
                    byte[] payload;
                    try { payload = UnigramSyncCrypto.seal(key, 2, administrationAAD(packet), bytes); } finally { Arrays.fill(bytes, (byte)0); }
                    packet.put("payload", UnigramSyncWire.b64(payload));
                    byte[] signed = new UnigramSyncClient.Writer("NX-SYNC-ADMINISTRATION\0v1\0").field(packet.getString("profile_id")).field(packet.getString("generation"))
                            .field(packet.getString("device_id")).field(packet.getString("operation_id")).counter(revision).counter(UnigramSyncWire.number(packet, "key_epoch")).raw(UnigramSyncCrypto.hash(payload)).finish();
                    packet.put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "device_seed", signed)));
                    config.put("administration_pending", packet); UnigramServerSync.save(slot, config);
                }
                JSONObject receipt;
                try { receipt = http.request("PUT", UnigramServerSync.path(config, "/server/administration"), packet, null).body; }
                catch (UnigramSyncHttp.HttpFailure conflict) {
                    if ("revision_conflict".equals(conflict.code)) { config.remove("administration_pending"); UnigramServerSync.save(slot, config); }
                    throw conflict;
                }
                if (!packet.getString("operation_id").equals(receipt.getString("operation_id")) || UnigramSyncWire.number(receipt, "revision") != UnigramSyncWire.number(packet, "expected_revision")+1) throw UnigramSyncWire.failed();
                config.remove("administration_pending"); config.put("administration_dirty", false).put("administration_revision", receipt.getString("revision")); UnigramServerSync.save(slot, config);
            } else if (remote != null && (revision > previous || !config.has("owner_seed"))) {
                if (!config.getString("profile_id").equals(remote.getString("profile_id")) || !config.getString("generation").equals(remote.getString("generation"))
                        || UnigramSyncWire.number(remote, "key_epoch") != UnigramSyncWire.number(config, "key_epoch") || revision != UnigramSyncWire.number(remote, "expected_revision")+1) throw UnigramSyncWire.failed();
                byte[] bytes = UnigramSyncCrypto.open(key, 2, administrationAAD(remote), UnigramSyncWire.unb64(remote.getString("payload")));
                JSONObject plain;
                try { plain = new JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)); } finally { Arrays.fill(bytes, (byte)0); }
                if (!UnigramSyncWire.account(plain).matches(UnigramSyncWire.account(config))) throw UnigramSyncWire.failed();
                byte[] seed = UnigramSyncWire.unb64(plain.getString("owner_seed"));
                try { if (!Arrays.equals(UnigramSyncCrypto.publicKey(seed), UnigramSyncWire.unb64(config.getString("owner_public_key")))) throw UnigramSyncWire.failed(); }
                finally { Arrays.fill(seed, (byte)0); }
                config.put("owner_seed", plain.getString("owner_seed"));
                if (!config.optBoolean("administration_opt_out") && plain.has("administration")) config.put("administration", plain.getJSONObject("administration"));
                config.put("administration_revision", Long.toString(revision)); UnigramServerSync.save(slot, config);
            }
        } finally { Arrays.fill(key, (byte)0); }
    }
    private static JSONObject command(JSONObject config, String action, String target, byte[] hash) throws Exception {
        JSONObject result = new JSONObject().put("operation_id", UnigramSyncWire.id());
        if (!target.isEmpty()) result.put("target", target);
        if (hash.length != 0) result.put("ticket_hash", UnigramSyncWire.b64(hash));
        byte[] signed = new UnigramSyncClient.Writer("NX-SYNC-SERVER\0v1\0").field(action).field(config.getString("profile_id"))
                .field(config.getString("generation")).field(result.getString("operation_id")).field(target).field(hash).finish();
        return result.put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "device_seed", signed)));
    }
    static Operation accounts(int slot, String after, UnigramServerSync.Callback callback) {
        Operation operation = new Operation();
        return work(slot, operation, () -> {
            JSONObject config = readAccount(slot, operation.account);
            if (config == null || !config.optBoolean("connected")) return UnigramServerSync.ok("not_connected");
            if (!after.isEmpty() && !UnigramSyncClient.validId(after)) throw UnigramSyncWire.failed();
            try (UnigramSyncHttp http = new UnigramSyncHttp(config)) {
                operation.attach(http);
                JSONObject page = http.request("GET", UnigramServerSync.path(config, "/server/accounts" + (after.isEmpty() ? "" : "/" + after)), null, null).body;
                String next = page.getString("next");
                if (page.getJSONArray("accounts").length() > 50 || !next.isEmpty() && !UnigramSyncClient.validId(next)) throw UnigramSyncWire.failed();
                return new UnigramServerSync.Result("server_accounts", page.toString(), null);
            } finally { UnigramServerSync.transport = null; }
        }, callback);
    }
    static Operation invite(int slot, UnigramServerSync.Callback callback) {
        Operation operation = new Operation();
        return work(slot, operation, () -> {
            JSONObject config = readAccount(slot, operation.account);
            if (config == null || !config.optBoolean("connected")) return UnigramServerSync.ok("not_connected");
            JSONObject pending = config.optJSONObject("account_invitation");
            if (pending == null || pending.optLong("created") < System.currentTimeMillis()/1000-240) {
                String ticket = UnigramSyncWire.token();
                pending = new JSONObject().put("ticket", ticket).put("created", System.currentTimeMillis()/1000)
                        .put("command", command(config, "invite", "", UnigramSyncCrypto.hash(UnigramSyncWire.utf8(ticket))));
                config.put("account_invitation", pending); UnigramServerSync.save(slot, config);
            }
            try (UnigramSyncHttp http = new UnigramSyncHttp(config)) {
                operation.attach(http);
                JSONObject issued = http.request("POST", UnigramServerSync.path(config, "/server/invitations"), pending.getJSONObject("command"), null).body;
                if (UnigramSyncWire.number(issued, "expires_at") <= System.currentTimeMillis()/1000) { config.remove("account_invitation"); UnigramServerSync.save(slot, config); return UnigramServerSync.ok("invitation_expired"); }
                JSONObject code = new JSONObject().put("version", 1).put("kind", "bootstrap").put("endpoint", config.getString("endpoint"))
                        .put("pin", config.getString("pin")).put("generation", config.getString("generation"))
                        .put("ticket", pending.getString("ticket")).put("expires_at", issued.getString("expires_at"));
                return new UnigramServerSync.Result("account_invitation", UnigramSyncWire.code("nxsync1:", code), null);
            } finally { UnigramServerSync.transport = null; }
        }, callback);
    }
    static Operation revoke(int slot, String target, UnigramServerSync.Callback callback) {
        Operation operation = new Operation();
        return work(slot, operation, () -> {
            JSONObject config = readAccount(slot, operation.account);
            if (config == null || !config.optBoolean("connected")) return UnigramServerSync.ok("not_connected");
            if (!target.isEmpty() && !UnigramSyncClient.validId(target)) throw UnigramSyncWire.failed();
            JSONObject pending = config.optJSONObject("account_revoke");
            if (pending == null || !target.equals(pending.optString("target"))) { pending = command(config, "revoke", target, new byte[0]); config.put("account_revoke", pending); UnigramServerSync.save(slot, config); }
            try (UnigramSyncHttp http = new UnigramSyncHttp(config)) {
                operation.attach(http); http.request("POST", UnigramServerSync.path(config, "/server/revoke"), pending, null);
                config.remove("account_revoke"); config.remove("account_invitation"); UnigramServerSync.save(slot, config);
                return UnigramServerSync.ok("account_revoked_done");
            } finally { UnigramServerSync.transport = null; }
        }, callback);
    }
}
