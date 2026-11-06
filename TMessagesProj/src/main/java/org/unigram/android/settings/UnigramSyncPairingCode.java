package org.unigram.android.settings;

import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSyncClient;

final class UnigramSyncPairingCode {
    static final String OFFER = "nxpair-offer1:";
    static final String REQUEST_MESSAGE = "nxpair-request1:";

    enum Action { JOIN_OFFER, APPROVE_REQUEST, ACCEPT_INVITATION, INVALID }

    static Action action(String code, boolean connected) {
        if (code == null) return Action.INVALID;
        if (code.startsWith(OFFER)) return connected ? Action.INVALID : Action.JOIN_OFFER;
        if (code.startsWith(UnigramSyncPairing.REQUEST)) return connected ? Action.APPROVE_REQUEST : Action.INVALID;
        if (code.startsWith("nxsync1:") && !connected) return Action.ACCEPT_INVITATION;
        return Action.INVALID;
    }

    static byte[] offerAAD(JSONObject value) throws Exception {
        return new UnigramSyncClient.Writer("NX-SYNC-QR-OFFER\0v1\0")
                .field(value.getString("user_id")).flag(value.getBoolean("test"))
                .field(value.getString("profile_id")).field(value.getString("generation"))
                .field(value.getString("endpoint")).field(value.getString("request_id"))
                .counter(UnigramSyncWire.number(value, "expires_at")).finish();
    }

    static JSONObject parseOffer(String code, UnigramSettingsFile.Account account, long now) throws Exception {
        JSONObject value = UnigramSyncWire.code(OFFER, code);
        long remaining = UnigramSyncWire.number(value, "expires_at") - now;
        java.net.URI url = new java.net.URI(value.getString("endpoint"));
        if (!UnigramSyncWire.account(value).matches(account) || !"https".equals(url.getScheme())
                || url.getHost() == null || url.getPort() == 0 || url.getPort() > 65535 || url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null
                || !(url.getRawPath().isEmpty() || "/".equals(url.getRawPath()))
                || UnigramSyncWire.unb64(value.getString("reply_key")).length != 32 || remaining <= 0 || remaining > 360
                || !("desktop".equals(value.getString("platform")) || "android".equals(value.getString("platform")))) throw UnigramSyncWire.failed();
        for (String key : new String[]{"profile_id", "generation", "request_id"}) {
            if (!UnigramSyncClient.validId(value.getString(key))) throw UnigramSyncWire.failed();
        }
        return value;
    }

    static void bindTarget(JSONObject request, JSONObject offer) throws Exception {
        for (String key : new String[]{"profile_id", "generation", "endpoint"}) request.put("target_" + key, offer.getString(key));
    }

    static void verifyTarget(JSONObject request, JSONObject config) throws Exception {
        for (String key : new String[]{"profile_id", "generation", "endpoint"}) {
            if (!config.getString(key).equals(request.getString("target_" + key))) throw UnigramSyncWire.failed();
        }
    }

    static void verifyReply(JSONObject invitation, JSONObject offer) throws Exception {
        for (String key : new String[]{"profile_id", "generation", "endpoint"}) {
            if (!offer.getString(key).equals(invitation.getString(key))) throw UnigramSyncWire.failed();
        }
    }
}
