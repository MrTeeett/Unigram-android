package org.unigram.android.proxy;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/** Structured outbound fields. Updates preserve all unedited transport extras. */
final class UnigramXrayNodeFields {
    static final int TEXT = 0, PORT = 1, NUMBER = 2, BOOLEAN = 3, LIST = 4;
    static final class Field {
        final String path, ru, en, section, network, security;
        final int type;
        final String[] choices;
        final boolean required;
        Field(String path, String ru, String en, String section, int type, String[] choices, String network, String security, boolean required) {
            this.path = path; this.ru = ru; this.en = en; this.section = section; this.type = type;
            this.choices = choices; this.network = network; this.security = security; this.required = required;
        }
    }
    private final ArrayList<Field> fields = new ArrayList<>();
    static String network(String value) {
        value = value.trim().toLowerCase(java.util.Locale.ROOT);
        return value.equals("websocket") ? "ws" : value.equals("splithttp") ? "xhttp" : value;
    }
    private void add(String path, String ru, String en, String section) { add(path, ru, en, section, TEXT, null, "", "", false); }
    private void add(String path, String ru, String en, String section, int type, String[] choices, String network, String security, boolean required) {
        fields.add(new Field(path, ru, en, section, type, choices, network, security, required));
    }

    static Object value(JSONObject root, String path) {
        Object value = root;
        for (String part : path.split("/")) {
            if (value instanceof JSONObject) value = ((JSONObject)value).opt(part);
            else if (value instanceof JSONArray) {
                try { value = ((JSONArray)value).opt(Integer.parseInt(part)); } catch (NumberFormatException invalid) { return null; }
            } else return null;
        }
        return value;
    }
    static String text(JSONObject root, Field field) {
        Object value = value(root, field.path);
        if (field.type == BOOLEAN) return Boolean.TRUE.equals(value) ? "true" : "false";
        if (field.type == LIST) {
            StringBuilder list = new StringBuilder();
            if (value instanceof JSONArray) for (int i = 0; i < ((JSONArray)value).length(); i++) {
                if (i != 0) list.append(','); list.append(((JSONArray)value).optString(i));
            }
            return list.toString();
        }
        if (value != null && value != JSONObject.NULL) return String.valueOf(value);
        if (field.path.equals("streamSettings/network")) return "raw";
        if (field.path.equals("streamSettings/security")) return "none";
        return "";
    }
    private static void put(Object root, String[] path, int index, Object replacement) throws Exception {
        String key = path[index];
        Object child = root instanceof JSONObject ? ((JSONObject)root).opt(key) : ((JSONArray)root).opt(Integer.parseInt(key));
        if (index + 1 == path.length) child = replacement;
        else {
            if (!(child instanceof JSONObject) && !(child instanceof JSONArray)) child = path[index + 1].equals("0") ? new JSONArray() : new JSONObject();
            put(child, path, index + 1, replacement);
        }
        if (root instanceof JSONObject) ((JSONObject)root).put(key, child);
        else ((JSONArray)root).put(Integer.parseInt(key), child);
    }
    static void apply(JSONObject root, Field field, String text) throws Exception {
        if (text.equals(text(root, field))) return;
        Object replacement = text;
        if (field.type == BOOLEAN) replacement = text.equals("true");
        else if (field.type == NUMBER || field.type == PORT) replacement = text.isEmpty() ? null : Integer.valueOf(text);
        else if (field.type == LIST) {
            JSONArray list = new JSONArray();
            for (String entry : text.split(",")) if (!entry.trim().isEmpty()) list.put(entry.trim());
            replacement = list;
        }
        put(root, field.path.split("/"), 0, replacement);
    }

    static ArrayList<Field> fields(JSONObject root) {
        UnigramXrayNodeFields model = new UnigramXrayNodeFields();
        String protocol = root.optString("protocol");
        JSONObject settings = root.optJSONObject("settings");
        if (settings == null) settings = new JSONObject();
        boolean vnext = settings.optJSONArray("vnext") != null, servers = settings.optJSONArray("servers") != null;
        String endpoint = "settings/" + (vnext ? "vnext/0/" : servers ? "servers/0/" : "");
        String user = endpoint + (vnext || (servers && (protocol.equals("socks") || protocol.equals("http"))) ? "users/0/" : "");
        model.add("tag", "Название", "Name", "main");
        model.add(endpoint + "address", "Адрес", "Address", "main", TEXT, null, "", "", true);
        model.add(endpoint + "port", "Порт", "Port", "main", PORT, null, "", "", true);
        if (protocol.equals("vless") || protocol.equals("vmess")) {
            model.add(user + "id", "UUID", "UUID", "account", TEXT, null, "", "", true);
            if (protocol.equals("vless")) {
                model.add(user + "encryption", "Шифрование", "Encryption", "account");
                model.add(user + "flow", "Flow", "Flow", "account", TEXT, new String[]{"", "xtls-rprx-vision"}, "", "", false);
            } else {
                model.add(user + "security", "Шифрование", "Encryption", "account", TEXT, new String[]{"auto", "aes-128-gcm", "chacha20-poly1305", "none"}, "", "", false);
                model.add(user + "alterId", "Alter ID", "Alter ID", "account", NUMBER, null, "", "", false);
            }
        } else if (protocol.equals("hysteria")) model.add("streamSettings/hysteriaSettings/auth", "Пароль", "Password", "account");
        else {
            boolean auth = protocol.equals("socks") || protocol.equals("http");
            if (auth) model.add(user + "user", "Логин", "Username", "account");
            model.add(auth ? user + "pass" : endpoint + "password", "Пароль", "Password", "account");
            if (protocol.equals("shadowsocks")) model.add(endpoint + "method", "Шифрование", "Encryption", "account");
        }
        model.add("streamSettings/network", "Транспорт", "Transport", "transport", TEXT,
                new String[]{"raw", "tcp", "ws", "grpc", "xhttp", "httpupgrade", "hysteria"}, "", "", false);
        model.add("streamSettings/security", "Безопасность", "Security", "security", TEXT, new String[]{"none", "tls", "reality"}, "", "", false);
        for (String kind : new String[]{"tls", "reality"}) {
            String prefix = "streamSettings/" + kind + "Settings/";
            model.add(prefix + "serverName", "SNI", "SNI", "security", TEXT, null, "", kind, false);
            model.add(prefix + "fingerprint", "Отпечаток (fingerprint)", "Fingerprint", "security", TEXT,
                    new String[]{"", "chrome", "firefox", "safari", "random", "randomized"}, "", kind, false);
            if (kind.equals("reality")) {
                String key = value(root, prefix + "password") != null ? "password" : "publicKey";
                model.add(prefix + key, "Reality Public Key", "Reality Public Key", "security", TEXT, null, "", kind, false);
                model.add(prefix + "shortId", "Reality Short ID", "Reality Short ID", "security", TEXT, null, "", kind, false);
                model.add(prefix + "spiderX", "Reality SpiderX", "Reality SpiderX", "security", TEXT, null, "", kind, false);
            } else model.add(prefix + "alpn", "ALPN (через запятую)", "ALPN (comma separated)", "security", LIST, null, "", kind, false);
        }
        for (String kind : new String[]{"ws", "xhttp", "httpupgrade"}) {
            String section = kind.equals("xhttp") && value(root, "streamSettings/xhttpSettings") == null
                    && value(root, "streamSettings/splithttpSettings") != null ? "splithttp" : kind;
            String prefix = "streamSettings/" + section + "Settings/", host = prefix + "host";
            Object headers = value(root, prefix + "headers");
            if (kind.equals("ws") && value(root, host) == null && headers instanceof JSONObject) {
                java.util.Iterator<String> names = ((JSONObject)headers).keys();
                while (names.hasNext()) { String name = names.next(); if (name.equalsIgnoreCase("Host")) host = prefix + "headers/" + name; }
            }
            model.add(host, "Host", "Host", "transport", TEXT, null, kind, "", false);
            model.add(prefix + "path", "Путь", "Path", "transport", TEXT, null, kind, "", false);
            if (kind.equals("xhttp")) model.add(prefix + "mode", "Режим XHTTP", "XHTTP mode", "transport", TEXT,
                    new String[]{"auto", "packet-up", "stream-up", "stream-one"}, kind, "", false);
        }
        model.add("streamSettings/grpcSettings/authority", "Authority / Host", "Authority / Host", "transport", TEXT, null, "grpc", "", false);
        model.add("streamSettings/grpcSettings/serviceName", "Имя сервиса (serviceName)", "Service name", "transport", TEXT, null, "grpc", "", false);
        model.add("streamSettings/grpcSettings/multiMode", "Мульти-режим gRPC", "gRPC multi mode", "transport", BOOLEAN, null, "grpc", "", false);
        model.add("mux/enabled", "Мультиплексирование", "Multiplexing", "other", BOOLEAN, null, "", "", false);
        model.add("mux/concurrency", "Число соединений mux", "Mux concurrency", "other", NUMBER, null, "", "", false);
        return model.fields;
    }
}
