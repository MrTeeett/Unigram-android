package org.unigram.android.proxy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Set;

/** Builds an app-owned configuration from proxy outbounds, never a remote root configuration. */
public final class UnigramXrayConfig {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    public static final int MAX_NODES = 256;
    // Bump when projection rules change so HTTP 304 cannot retain an obsolete list.
    public static final int PROJECTION_VERSION = 2;
    private static final Set<String> PROTOCOLS = new HashSet<>(Arrays.asList(
            "vless", "vmess", "trojan", "shadowsocks", "socks", "http", "hysteria"));
    private static final Set<String> FORBIDDEN = new HashSet<>(Arrays.asList(
            "env", "inbounds", "routing", "reverse", "bridge", "bridges", "api", "metrics",
            "sockopt", "dialerProxy", "proxySettings", "sendThrough", "certificates",
            "certificateFile", "keyFile", "masterKeyLog", "keyLog", "interface",
            "tun"));

    private UnigramXrayConfig() {}

    public static String revalidationEtag(JSONObject source) {
        JSONArray nodes = source.optJSONArray("nodes");
        return source.optInt("projectionVersion") == PROJECTION_VERSION && nodes != null && nodes.length() != 0
                ? source.optString("etag") : "";
    }

    private static boolean safeMask(Object value) {
        if (!(value instanceof JSONObject)) return false;
        JSONObject mask = (JSONObject)value;
        JSONArray tcp = mask.optJSONArray("tcp"), udp = mask.optJSONArray("udp");
        JSONObject quic = mask.optJSONObject("quicParams");
        if ((tcp != null && tcp.length() != 0) || (quic != null && quic.optBoolean("debug"))) return false;
        if (udp != null) {
            if (udp.length() > 8) return false;
            for (int i = 0; i < udp.length(); i++) {
                JSONObject item = udp.optJSONObject(i);
                String type = item == null ? "" : item.optString("type");
                if (!type.equals("salamander") && !type.equals("udphop")) return false;
            }
        }
        return true;
    }

    private static void safe(Object value, int depth) throws Exception {
        if (depth > 24) throw new IOException("Invalid proxy node");
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject)value;
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (FORBIDDEN.contains(key) || ((key.equals("allowInsecure") || key.equals("insecure"))
                        && object.optBoolean(key)) || ((key.equals("finalmask") || key.equals("finalMask"))
                        && !safeMask(object.get(key)))) throw new IOException("Unsupported proxy node options");
                safe(object.get(key), depth + 1);
            }
        } else if (value instanceof JSONArray) {
            JSONArray array = (JSONArray)value;
            for (int i = 0; i < array.length(); i++) safe(array.get(i), depth + 1);
        }
    }

    public static JSONArray nodes(JSONObject converted) throws Exception {
        JSONArray source = converted.getJSONArray("outbounds");
        if (source.length() == 0 || source.length() > MAX_NODES) throw new IOException("Invalid node count");
        JSONArray result = new JSONArray();
        HashMap<String, Integer> identities = new HashMap<>();
        for (int i = 0; i < source.length(); i++) {
            JSONObject outbound = new JSONObject(source.getJSONObject(i).toString());
            if (!PROTOCOLS.contains(outbound.optString("protocol"))) continue;
            try { safe(outbound, 0); } catch (IOException unsupported) { continue; }
            String name = outbound.optString("tag", "");
            if (name.isEmpty()) name = outbound.optString("protocol") + " " + (i + 1);
            name = name.replaceAll("[\\p{Cntrl}]", "");
            if (name.length() > 120) name = name.substring(0, 120);
            outbound.remove("tag");
            String id = identity(outbound);
            int occurrence = identities.containsKey(id) ? identities.get(id) + 1 : 1;
            identities.put(id, occurrence);
            if (occurrence > 1) id += "-" + occurrence;
            result.put(new JSONObject().put("id", id).put("name", name).put("outbound", outbound));
        }
        if (result.length() == 0) throw new IOException("No supported proxy nodes");
        if (result.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new IOException("Node list too large");
        return result;
    }

    public static int inputNodeCount(String text) {
        String plain = text.trim();
        try {
            if (!plain.startsWith("{") && !plain.contains("://"))
                plain = new String(android.util.Base64.decode(plain.replace('-', '+').replace('_', '/'), android.util.Base64.DEFAULT), StandardCharsets.UTF_8).trim();
            if (plain.startsWith("{")) {
                JSONArray array = new JSONObject(plain).optJSONArray("outbounds");
                return array == null ? 0 : array.length();
            }
            int count = 0;
            for (String line : plain.split("\n")) if (line.trim().matches("^[a-zA-Z0-9+.-]+://.*")) ++count;
            return count;
        } catch (Exception invalid) { return 0; }
    }

    public static JSONObject effectiveNode(JSONObject source, JSONObject original) throws Exception {
        JSONObject node = new JSONObject(original.toString());
        JSONObject overrides = source.optJSONObject("overrides");
        JSONObject value = overrides == null ? null : overrides.optJSONObject(node.getString("id"));
        if (value != null) node.put("outbound", value.getJSONObject("outbound")).put("name", value.getString("name")).put("edited", true);
        return node;
    }

    public static void preserveOverrides(JSONObject previous, JSONObject source) throws Exception {
        JSONObject old = previous == null ? null : previous.optJSONObject("overrides"), retained = new JSONObject();
        JSONArray nodes = source.getJSONArray("nodes");
        if (old != null) for (int i = 0; i < nodes.length(); i++) {
            String id = nodes.getJSONObject(i).getString("id");
            if (old.has(id)) retained.put(id, old.get(id));
        }
        source.put("overrides", retained);
    }

    private static String canonical(Object value) throws Exception {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject)value;
            java.util.ArrayList<String> keys = new java.util.ArrayList<>();
            Iterator<String> iterator = object.keys();
            while (iterator.hasNext()) keys.add(iterator.next());
            java.util.Collections.sort(keys);
            StringBuilder result = new StringBuilder("{");
            for (String key : keys) result.append(JSONObject.quote(key)).append(':').append(canonical(object.get(key))).append(',');
            return result.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray)value;
            StringBuilder result = new StringBuilder("[");
            for (int i = 0; i < array.length(); i++) result.append(canonical(array.get(i))).append(',');
            return result.append(']').toString();
        }
        return value instanceof String ? JSONObject.quote((String)value) : String.valueOf(value);
    }

    private static String identity(JSONObject node) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical(node).getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte value : hash) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }

    public static JSONObject configuration(JSONObject node, int socks, int http, String user, String password) throws Exception {
        JSONObject outbound = new JSONObject(node.getJSONObject("outbound").toString());
        if (!PROTOCOLS.contains(outbound.optString("protocol"))) throw new IOException("Unsupported proxy node");
        safe(outbound, 0);
        outbound.put("tag", "unigram-proxy");
        JSONArray accounts = new JSONArray().put(new JSONObject().put("user", user).put("pass", password));
        JSONArray inbounds = new JSONArray().put(new JSONObject().put("listen", "127.0.0.1")
                .put("port", socks).put("protocol", "socks").put("tag", "unigram-socks")
                .put("settings", new JSONObject().put("auth", "password").put("accounts", accounts).put("udp", false)));
        if (http != 0) inbounds.put(new JSONObject().put("listen", "127.0.0.1").put("port", http)
                .put("protocol", "http").put("tag", "unigram-http").put("settings", new JSONObject().put("accounts", accounts)));
        return new JSONObject().put("log", new JSONObject().put("loglevel", "none"))
                .put("inbounds", inbounds).put("outbounds", new JSONArray().put(outbound));
    }
}
