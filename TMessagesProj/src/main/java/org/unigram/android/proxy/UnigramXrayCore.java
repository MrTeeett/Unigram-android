package org.unigram.android.proxy;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import libXray.LibXray;

final class UnigramXrayCore {
    private UnigramXrayCore() {}

    static void networkChanged() {
        // This is an app proxy, not a VPN. The Android build has a libc resolver;
        // retain its system DNS selection, fallback and Private DNS/VPN policy.
        // A raw first-server override forces Go DNS and bypasses that policy.
        LibXray.resetDNS();
    }

    static JSONObject invoke(String method, JSONObject payload) throws Exception {
        String response = LibXray.invoke(new JSONObject().put("apiVersion", 3)
                .put("method", method).put("payload", payload).toString());
        if (response == null || response.length() > 16 * 1024 * 1024) throw new IOException("Invalid core response");
        if (method.equals("convertShareLinksToXrayJson") && (response.length() > 4 * 1024 * 1024
                || response.getBytes(StandardCharsets.UTF_8).length > 4 * 1024 * 1024)) throw new IOException("Node response too large");
        JSONObject value = new JSONObject(response);
        if (!value.optBoolean("success")) throw new IOException("Xray operation failed");
        return value.getJSONObject("data");
    }

    static void stop() throws Exception {
        try { invoke("stopXray", new JSONObject()); }
        finally { LibXray.resetDNS(); }
    }
}
