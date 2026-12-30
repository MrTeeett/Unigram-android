package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSyncClient;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.Consumer;

final class UnigramSyncPairing implements NotificationCenter.NotificationCenterDelegate {
    static final String REQUEST = "nxpair1:";
    private static final String REPLY = "nxpair-reply1:";
    private static final long LIFETIME = 300000;
    private final int slot;
    private final UnigramServerSync.Callback done;
    private final Consumer<String> ready;
    private final Runnable expiry = () -> finish(UnigramServerSync.ok("pairing_expired"));
    private JSONObject request;
    private JSONObject offer;
    private boolean offering;
    private long deadline;
    private int historyRequest;
    private boolean stopped;
    private boolean joining;

    UnigramSyncPairing(int slot, Consumer<String> ready, UnigramServerSync.Callback done) {
        this.slot = slot; this.ready = ready; this.done = done;
    }

    void start() {
        UnigramServerSync.deviceRequest(slot, result -> {
            if (stopped) return;
            if (result.code == null) { finish(result); return; }
            try {
                request = UnigramSyncWire.code("nxdevice1:", result.code);
                request.put("request_id", UnigramSyncWire.id()).put("reply_key", UnigramSyncWire.b64(UnigramSyncCrypto.random(32)))
                        .put("expires_at", Long.toString(System.currentTimeMillis() / 1000 + LIFETIME / 1000))
                        .put("platform", "android");
                listen();
                ready.accept(UnigramSyncWire.code(REQUEST, request));
                fetch();
            } catch (Exception invalid) { finish(UnigramServerSync.ok("unavailable")); }
        });
    }

    private void listen() {
        deadline = SystemClock.elapsedRealtime() + LIFETIME;
        NotificationCenter center = NotificationCenter.getInstance(slot);
        center.addObserver(this, NotificationCenter.didReceiveNewMessages);
        center.addObserver(this, NotificationCenter.didUpdateConnectionState);
        center.addObserver(this, NotificationCenter.appDidLogout);
        AndroidUtilities.runOnUIThread(expiry, LIFETIME);
    }

    void offer() {
        offering = true;
        UnigramServerSync.deviceOffer(slot, result -> {
            if (stopped) return;
            if (result.code == null) { finish(result); return; }
            try {
                request = UnigramSyncWire.code(UnigramSyncPairingCode.OFFER, result.code);
                request.put("request_id", UnigramSyncWire.id()).put("reply_key", UnigramSyncWire.b64(UnigramSyncCrypto.random(32)))
                        .put("expires_at", Long.toString(System.currentTimeMillis() / 1000 + LIFETIME / 1000)).put("platform", "android");
                listen(); ready.accept(UnigramSyncWire.code(UnigramSyncPairingCode.OFFER, request)); fetch();
            } catch (Exception invalid) { finish(UnigramServerSync.ok("unavailable")); }
        });
    }

    void join(String code) {
        try {
            offer = UnigramSyncPairingCode.parseOffer(code, UnigramSettingsTransfer.account(slot), System.currentTimeMillis() / 1000);
        } catch (Exception invalid) { finish(UnigramServerSync.ok("pairing_invalid")); return; }
        UnigramServerSync.deviceRequest(slot, result -> {
            if (stopped) return;
            if (result.code == null) { finish(result); return; }
            try {
                offer = UnigramSyncPairingCode.parseOffer(code, UnigramSettingsTransfer.account(slot), System.currentTimeMillis() / 1000);
                request = UnigramSyncWire.code("nxdevice1:", result.code);
                request.put("request_id", UnigramSyncWire.id()).put("reply_key", UnigramSyncWire.b64(UnigramSyncCrypto.random(32)))
                        .put("expires_at", Long.toString(System.currentTimeMillis() / 1000 + LIFETIME / 1000)).put("platform", "android");
                UnigramSyncPairingCode.bindTarget(request, offer);
                listen();
                byte[] encrypted = UnigramSyncWire.crypt(offer, "reply_key", 2, UnigramSyncPairingCode.offerAAD(offer), UnigramSyncWire.utf8(UnigramSyncWire.code(REQUEST, request)), true);
                send(slot, UnigramSyncWire.accountScope(UnigramSyncWire.account(offer)), UnigramSyncPairingCode.REQUEST_MESSAGE + offer.getString("request_id") + ":" + UnigramSyncWire.b64(encrypted), sent -> {
                    if (stopped) return;
                    if (!"pairing_sent".equals(sent.message)) finish(sent);
                    else ready.accept("");
                });
                fetch();
            } catch (Exception invalid) { finish(UnigramServerSync.ok("pairing_invalid")); }
        });
    }

    static JSONObject parse(int slot, String code) throws Exception {
        JSONObject value = UnigramSyncWire.code(REQUEST, code);
        long remaining = UnigramSyncWire.number(value, "expires_at") - System.currentTimeMillis() / 1000;
        if (!UnigramSyncWire.account(value).matches(UnigramSettingsTransfer.account(slot))
                || !UnigramSyncClient.validId(value.getString("device_id")) || !UnigramSyncClient.validId(value.getString("request_id"))
                || UnigramSyncWire.unb64(value.getString("public_key")).length != 32
                || UnigramSyncWire.unb64(value.getString("reply_key")).length != 32
                || remaining <= 0 || remaining > 360
                || !("android".equals(value.getString("platform")) || "desktop".equals(value.getString("platform")))) throw UnigramSyncWire.failed();
        return value;
    }

    private static byte[] aad(JSONObject value) throws Exception {
        return new UnigramSyncClient.Writer("NX-SYNC-QR\0v1\0")
                .field(value.getString("user_id")).flag(value.getBoolean("test"))
                .field(value.getString("device_id")).field(UnigramSyncWire.unb64(value.getString("public_key")))
                .field(value.getString("request_id")).counter(UnigramSyncWire.number(value, "expires_at")).finish();
    }

    static void approve(int slot, String code, UnigramServerSync.Callback done) {
        try {
            JSONObject value = parse(slot, code);
            UnigramServerSync.addDevice(slot, UnigramSyncWire.code("nxdevice1:", value), result -> {
                if (result.code == null) { done.complete(result); return; }
                try {
                    parse(slot, code);
                    String scope = UnigramSyncWire.accountScope(UnigramSyncWire.account(value));
                    byte[] encrypted = UnigramSyncWire.crypt(value, "reply_key", 2, aad(value), UnigramSyncWire.utf8(result.code), true);
                    send(slot, scope, REPLY + value.getString("request_id") + ":" + UnigramSyncWire.b64(encrypted), done);
                } catch (Exception invalid) { done.complete(UnigramServerSync.ok("pairing_expired")); }
            });
        } catch (Exception invalid) { done.complete(UnigramServerSync.ok("pairing_invalid")); }
    }

    private static void send(int slot, String scope, String text, UnigramServerSync.Callback done) throws Exception {
        TLRPC.TL_messages_sendMessage send = new TLRPC.TL_messages_sendMessage();
        send.peer = new TLGen_InputPeer_inputPeerSelf(); send.silent = true; send.no_webpage = true;
        send.message = text;
        send.random_id = java.nio.ByteBuffer.wrap(UnigramSyncCrypto.random(8)).getLong();
        ConnectionsManager.getInstance(slot).sendRequest(send, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (error != null || !(response instanceof TLGen_Updates)) { done.complete(UnigramServerSync.ok("pairing_delivery_failed")); return; }
            TLGen_Updates updates = (TLGen_Updates) response;
            int id = 0;
            if (updates instanceof TLGen_Updates_updateShortSentMessage) id = updates.id;
            else for (TLGen_Update update : updates.updates) {
                if (update instanceof TLGen_Update_updateMessageID sent && sent.random_id == send.random_id) id = sent.id;
                else if (update instanceof TLGen_Update_updateNewMessage added && send.message.equals(added.message.message)) id = added.message.id;
            }
            if (id > 0) remember(slot, scope, id, System.currentTimeMillis() / 1000 + LIFETIME / 1000);
            if (!sameAccount(slot, scope)) return;
            MessagesController.getInstance(slot).processUpdates(updates, false);
            done.complete(UnigramServerSync.ok("pairing_sent"));
        }));
    }

    private void fetch() {
        if (stopped || joining || request == null || historyRequest != 0 || ApplicationLoader.mainInterfacePaused) return;
        if (SystemClock.elapsedRealtime() >= deadline) { expiry.run(); return; }
        TLMethod_messages_getHistory query = new TLMethod_messages_getHistory();
        query.peer = new TLGen_InputPeer_inputPeerSelf(); query.limit = 16;
        historyRequest = ConnectionsManager.getInstance(slot).sendRequest(query, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            historyRequest = 0;
            if (stopped || joining) return;
            if (response instanceof TLGen_messages_Messages) {
                for (TLRPC.Message message : ((TLGen_messages_Messages) response).messages) accept(message);
            }
        }));
    }

    void resume() { fetch(); }

    private void accept(TLRPC.Message message) {
        if (stopped || joining || request == null || ApplicationLoader.mainInterfacePaused || message.id <= 0 || message.peer_id == null
                || message.peer_id.user_id != UserConfig.getInstance(slot).getClientUserId()
                || message.message == null) return;
        try {
            String prefix = (offering ? UnigramSyncPairingCode.REQUEST_MESSAGE : REPLY) + request.getString("request_id") + ":";
            if (!message.message.startsWith(prefix) || message.message.length() > 4096) return;
            if (!UnigramSyncWire.account(request).matches(UnigramSettingsTransfer.account(slot))) { stop(); return; }
            if (SystemClock.elapsedRealtime() >= deadline) { expiry.run(); return; }
            byte[] plaintext = UnigramSyncWire.crypt(request, "reply_key", 2, offering ? UnigramSyncPairingCode.offerAAD(request) : aad(request), UnigramSyncWire.unb64(message.message.substring(prefix.length())), false);
            String code;
            try { code = new String(plaintext, java.nio.charset.StandardCharsets.UTF_8); }
            finally { Arrays.fill(plaintext, (byte) 0); }
            if (offering) {
                JSONObject active = UnigramSyncPairingCode.parseOffer(UnigramSyncWire.code(UnigramSyncPairingCode.OFFER, request), UnigramSettingsTransfer.account(slot), System.currentTimeMillis() / 1000);
                JSONObject device = parse(slot, code);
                UnigramSyncPairingCode.verifyTarget(device, active);
                delete(slot, message.id, null);
                finish(new UnigramServerSync.Result("pairing_request", code, null)); return;
            }
            JSONObject invitation = UnigramSyncWire.code("nxsync1:", code);
            if (!"join".equals(invitation.getString("kind")) || !request.getString("device_id").equals(invitation.getString("device_id"))) return;
            if (offer != null) UnigramSyncPairingCode.verifyReply(invitation, offer);
            joining = true;
            delete(slot, message.id, null);
            UnigramServerSync.connect(slot, code, this::finish);
        } catch (Exception invalid) { }
    }

    @Override public void didReceivedNotification(int id, int account, Object... args) {
        if (stopped || account != slot) return;
        if (id == NotificationCenter.appDidLogout) { stop(); return; }
        if (id == NotificationCenter.didUpdateConnectionState) { fetch(); return; }
        if (id == NotificationCenter.didReceiveNewMessages && (Long) args[0] == UserConfig.getInstance(slot).getClientUserId()) {
            for (MessageObject message : (ArrayList<MessageObject>) args[1]) accept(message.messageOwner);
        }
    }

    private void finish(UnigramServerSync.Result result) {
        if (stopped) return;
        joining = false; stop(); done.complete(result);
    }

    void stop() {
        if (stopped) return;
        stopped = true;
        if (joining) UnigramServerSync.policyChanged();
        AndroidUtilities.cancelRunOnUIThread(expiry);
        NotificationCenter center = NotificationCenter.getInstance(slot);
        center.removeObserver(this, NotificationCenter.didReceiveNewMessages);
        center.removeObserver(this, NotificationCenter.didUpdateConnectionState);
        center.removeObserver(this, NotificationCenter.appDidLogout);
        if (historyRequest != 0) ConnectionsManager.getInstance(slot).cancelRequest(historyRequest, true);
        historyRequest = 0;
        if (request != null) request.remove("reply_key");
        request = null; offer = null;
    }

    private static SharedPreferences cleanup() {
        return ApplicationLoader.applicationContext.getSharedPreferences("nx-sync-pairing-cleanup-v1", Context.MODE_PRIVATE);
    }

    private static boolean sameAccount(int slot, String scope) {
        try { return scope.equals(UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(slot))); }
        catch (Exception unavailable) { return false; }
    }

    private static void remember(int slot, String scope, int id, long expires) {
        try {
            String key = scope + ":" + id;
            if (cleanup().edit().putLong(key, expires).commit()) scheduleDelete(slot, key, id, expires);
            else if (sameAccount(slot, scope)) delete(slot, id, null);
        } catch (Exception invalid) { if (sameAccount(slot, scope)) delete(slot, id, null); }
    }

    static void restoreCleanup() {
        for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
            if (!UserConfig.getInstance(slot).isClientActivated()) continue;
            try {
                String prefix = UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(slot)) + ":";
                for (String key : cleanup().getAll().keySet()) if (key.startsWith(prefix)) {
                    int id = Integer.parseInt(key.substring(prefix.length()));
                    if (id > 0) scheduleDelete(slot, key, id, cleanup().getLong(key, 0));
                }
            } catch (Exception invalid) { }
        }
    }

    private static void scheduleDelete(int slot, String key, int id, long expires) {
        AndroidUtilities.runOnUIThread(() -> {
            try {
                if (!key.startsWith(UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(slot)) + ":")) return;
                delete(slot, id, () -> cleanup().edit().remove(key).apply());
            } catch (Exception invalid) { }
        }, Math.max(0, Math.min(LIFETIME, expires * 1000 - System.currentTimeMillis())));
    }

    private static void delete(int slot, int id, Runnable done) {
        final String scope;
        final long self;
        try {
            scope = UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(slot));
            self = UserConfig.getInstance(slot).getClientUserId();
        } catch (Exception unavailable) { return; }
        ArrayList<Integer> ids = new ArrayList<>(); ids.add(id);
        TLMethod_messages_deleteMessages query = new TLMethod_messages_deleteMessages();
        query.id = ids; query.revoke = true;
        ConnectionsManager.getInstance(slot).sendRequest(query, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (error != null) return;
            if (sameAccount(slot, scope)) MessagesController.getInstance(slot).deleteMessages(ids, null, null, self, 0, true, 0, true);
            if (done != null) done.run();
        }));
    }
}
