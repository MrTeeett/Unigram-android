package org.unigram.android.updates;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;

/** Unigram builds are ordered by the installed APK versionCode, including its flavor digit. */
final class UpdateFeed {
    private static final String REPO = "MrTeeett/Unigram-android";
    private static final String RELEASE = "https://github.com/" + REPO + "/releases/";
    private static final String DEV = "https://raw.githubusercontent.com/" + REPO + "/dev/updates/";
    static final int MAX_METADATA = 16 * 1024;
    static final long CHECK_INTERVAL = 6 * 60 * 60 * 1000L;

    final boolean dev;
    final String version, url, sha256;
    final int build;
    final long size;

    static boolean due(long now, long last) {
        return last <= 0 || now < last || now - last >= CHECK_INTERVAL;
    }

    static String manifest(boolean dev, String packageName) {
        return (dev ? DEV : RELEASE + "latest/download/") + packageName + ".json";
    }

    static boolean allowed(URI uri) {
        if (!"https".equals(uri.getScheme()) || uri.getRawUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getFragment() != null) return false;
        String host = uri.getHost();
        String path = uri.getRawPath();
        if ("github.com".equals(host)) return path.startsWith("/" + REPO + "/releases/");
        if ("raw.githubusercontent.com".equals(host)) return path.startsWith("/" + REPO + "/dev/updates/");
        return "release-assets.githubusercontent.com".equals(host)
                || "objects.githubusercontent.com".equals(host);
    }

    UpdateFeed(String json, boolean dev, String packageName) {
        JsonObject data = JsonParser.parseString(json).getAsJsonObject();
        for (String key : new String[] {"channel", "storage", "package", "version", "file", "sha256"}) {
            if (!data.has(key) || !data.get(key).isJsonPrimitive() || !data.getAsJsonPrimitive(key).isString()) {
                throw new IllegalArgumentException("Invalid update field: " + key);
            }
        }
        for (String key : new String[] {"build", "size"}) {
            if (!data.has(key) || !data.get(key).isJsonPrimitive() || !data.getAsJsonPrimitive(key).isNumber()) {
                throw new IllegalArgumentException("Invalid update number: " + key);
            }
        }
        this.dev = dev;
        String channel = dev ? "dev" : "stable";
        String file = data.get("file").getAsString();
        String storage = data.get("storage").getAsString();
        version = data.get("version").getAsString();
        build = Integer.parseInt(data.get("build").getAsString());
        size = Long.parseLong(data.get("size").getAsString());
        sha256 = data.get("sha256").getAsString();
        if (!channel.equals(data.get("channel").getAsString())
                || !packageName.equals(data.get("package").getAsString())
                || !file.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,180}\\.apk")
                || !version.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,47}")
                || !sha256.matches("[a-f0-9]{64}") || build <= 0 || size <= 0 || size > 1024L * 1024 * 1024
                || !("release".equals(storage) || dev && "branch".equals(storage))) {
            throw new IllegalArgumentException("Invalid Unigram update");
        }
        url = ("branch".equals(storage) ? DEV : RELEASE + (dev ? "download/dev/" : "latest/download/")) + file;
    }
}
