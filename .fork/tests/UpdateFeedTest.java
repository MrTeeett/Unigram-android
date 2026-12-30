package org.unigram.android.updates;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class UpdateFeedTest {
    private static final String APP = "org.unigram.messenger";
    private static final String STABLE = "https://github.com/MrTeeett/Unigram-android/releases/latest/download/";
    private static final String BRANCH = "https://raw.githubusercontent.com/MrTeeett/Unigram-android/dev/updates/";

    private static void reject(String json, boolean dev) {
        try {
            new UpdateFeed(json, dev, APP);
            throw new AssertionError(json);
        } catch (RuntimeException expected) {
        }
    }

    public static void main(String[] args) throws Exception {
        String json = "{\"channel\":\"stable\",\"storage\":\"release\",\"package\":\"" + APP
                + "\",\"build\":74959,\"version\":\"13.5.0\",\"size\":91,\"file\":\"Unigram.apk\","
                + "\"sha256\":\"" + "1".repeat(64) + "\"}";
        assert UpdateFeed.manifest(false, APP).equals(STABLE + APP + ".json");
        assert UpdateFeed.manifest(true, APP).equals(BRANCH + APP + ".json");
        assert new UpdateFeed(json, false, APP).url.equals(STABLE + "Unigram.apk");
        String dev = json.replace("stable", "dev");
        assert new UpdateFeed(dev, true, APP).url.contains("/releases/download/dev/Unigram.apk");
        assert new UpdateFeed(dev.replace("release", "branch"), true, APP).url.equals(BRANCH + "Unigram.apk");
        reject(json, true);
        reject(json.replace("release", "branch"), false);
        reject(json.replace(APP, "org.telegram"), false);
        reject(json.replace("Unigram.apk", "../bad.apk"), false);
        reject(json.replace("74959", "2147483648"), false);
        reject(json.replace("74959", "\"74959\""), false);
        reject(json.replace("91,", "1073741825,"), false);
        reject(json.replace("1111", "fffff"), false);
        reject("{}", false);
        assert UpdateFeed.allowed(URI.create(BRANCH + "file"));
        assert UpdateFeed.allowed(URI.create("https://release-assets.githubusercontent.com/file?signature=value"));
        assert !UpdateFeed.allowed(URI.create(STABLE.replace("https:", "http:")));
        assert !UpdateFeed.allowed(URI.create(STABLE.replace("github.com", "github.com.example.org")));
        assert !UpdateFeed.allowed(URI.create(STABLE.replace("MrTeeett", "another")));
        assert !UpdateFeed.allowed(URI.create(STABLE.replace("github.com", "user@github.com")));
        assert !UpdateFeed.due(500, 300);
        assert UpdateFeed.due(100, 300);
        assert UpdateFeed.due(300 + UpdateFeed.CHECK_INTERVAL, 300);
        assert UpdateFeed.due(100, 0);
        if (args.length > 0) {
            UpdateFeed actual = new UpdateFeed(Files.readString(Paths.get(args[0])), true, APP);
            assert actual.build == 74959 && actual.url.endsWith("/dev/Unigram.apk");
        }
    }
}
