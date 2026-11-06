package org.unigram.android.proxy;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.unigram.android.network.UnigramNetworkGateway;
import org.unigram.android.security.UnigramDeviceProfile;
import org.unigram.shared.contracts.UnigramNetworkPolicy;
import org.unigram.shared.contracts.UnigramNetworkPurpose;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SharedConfig;
import org.telegram.utils.proxy.ProxySettings;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Credentials;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** A single embedded core shared by this app's Telegram accounts. No VPN or system proxy is installed. */
public final class UnigramXray implements NotificationCenter.NotificationCenterDelegate {
    private static final UnigramXray INSTANCE = new UnigramXray();
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(r, "unigram-xray"));
    private static final OkHttpClient SUBSCRIPTION_HTTP = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS).build();
    private static final long RETRY_DELAY = 5 * 60000L;
    private static final String[] PROXY_STRINGS = {"proxy_ip", "proxy_user", "proxy_pass", "proxy_secret"};
    private static final String[] PROXY_FLAGS = {"proxy_enabled", "proxy_enabled_calls"};
    private static final ArrayList<Runnable> LISTENERS = new ArrayList<>();
    private static JSONArray sources = new JSONArray();
    private static boolean initialized, applying, starting, updating, autoScheduled, testing;
    private static int pendingLaunch;
    private static volatile int epoch, updateEpoch, probeEpoch;
    private static JSONObject runningConfiguration;
    private static final HashMap<String, Integer> DELAYS = new HashMap<>();
    private static volatile Call activeCall;
    private static volatile Route route;
    private static String status = "off", selected = "";
    private static long retryAt;
    private static final java.util.ArrayDeque<String> refreshQueue = new java.util.ArrayDeque<>();
    private static final Runnable AUTO = () -> {
        autoScheduled = false;
        if (automatic() && !enabled() && route == null && !starting && shouldActivate()
                && SystemClock.elapsedRealtime() >= retryAt) launch(false);
    };
    private static final Runnable REFRESH = () -> refresh(false);

    public static final class Route {
        public final int socks, http;
        public final String user, password;
        public final String webHost;
        private final okhttp3.Authenticator authenticator;
        Route(int socks, int http) {
            this.socks = socks; this.http = http;
            user = "unigram-xray-" + UUID.randomUUID(); password = UUID.randomUUID().toString();
            webHost = "unigram-" + UUID.randomUUID().toString().replace("-", "") + ".localhost";
            authenticator = (connection, response) -> {
                if (response.request().header("Proxy-Authorization") != null) return null;
                return response.request().newBuilder().header("Proxy-Authorization", Credentials.basic(user, password)).build();
            };
        }
    }

    private UnigramXray() {}
    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("nx_xray", Context.MODE_PRIVATE);
    }
    public static boolean enabled() { return prefs().getBoolean("enabled", false); }
    public static boolean automatic() { return prefs().getBoolean("automatic", false); }
    public static boolean autoUpdate() { return prefs().getBoolean("auto_update", false); }
    public static int intervalHours() { return Math.max(1, Math.min(168, prefs().getInt("interval", 12))); }
    public static String status() { return status; }
    public static boolean busy() { return starting || updating || testing; }
    public static boolean checking() { return testing; }
    public static Integer delay(String key) { return DELAYS.get(key); }
    public static int autoDelaySeconds() { return Math.max(1, Math.min(300, prefs().getInt("auto_delay", 15))); }
    public static boolean webviews() { return prefs().getBoolean("webviews", false); }
    static Route webRoute() { return webviews() ? route : null; }
    public static boolean active() { return route != null; }
    public static JSONArray sources() {
        try {
            // The settings list needs labels, not copies of transport credentials/configs.
            JSONArray result = new JSONArray();
            for (int i = 0; i < sources.length(); i++) {
                JSONObject source = sources.getJSONObject(i);
                JSONArray nodes = source.getJSONArray("nodes");
                JSONObject overrides = source.optJSONObject("overrides");
                JSONArray labels = new JSONArray();
                for (int j = 0; j < nodes.length(); j++) {
                    JSONObject original = nodes.getJSONObject(j);
                    String id = original.getString("id");
                    JSONObject value = overrides == null ? null : overrides.optJSONObject(id);
                    labels.put(new JSONObject().put("id", id).put("name", (value == null ? original : value).getString("name"))
                            .put("edited", value != null));
                }
                result.put(new JSONObject().put("id", source.getString("id")).put("url", source.optString("url"))
                        .put("checked", source.optLong("checked")).put("received", source.optInt("received", nodes.length()))
                        .put("nodes", labels));
            }
            return result;
        } catch (Exception invalid) { return new JSONArray(); }
    }
    public static String selected() { return selected; }
    public static void addListener(Runnable listener) { if (!LISTENERS.contains(listener)) LISTENERS.add(listener); }
    public static void removeListener(Runnable listener) { LISTENERS.remove(listener); }
    private static void notifyChanged() { for (Runnable listener : new ArrayList<>(LISTENERS)) listener.run(); }
    private static void status(String value) { status = value; notifyChanged(); }

    public static void start() {
        if (initialized || !UnigramDeviceProfile.isReady()) return;
        initialized = true;
        try { sources = new JSONArray(prefs().getString("sources", "[]")); }
        catch (Exception invalid) { status = "storage_failed"; }
        selected = prefs().getString("selected", "");
        restore();
        for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
            NotificationCenter.getInstance(slot).addObserver(INSTANCE, NotificationCenter.didUpdateConnectionState);
        }
        NotificationCenter.getGlobalInstance().addObserver(INSTANCE, NotificationCenter.proxySettingsChanged);
        if (enabled()) launch(true);
        evaluate(); scheduleRefresh();
    }

    private static boolean save() {
        String encoded = sources.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > 8 * 1024 * 1024) return false;
        String previousSources = prefs().getString("sources", "[]"), previousSelected = prefs().getString("selected", "");
        if (prefs().edit().putString("sources", encoded).putString("selected", selected).commit()) {
            HashSet<String> valid = new HashSet<>();
            try {
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject source = sources.getJSONObject(i);
                    JSONArray nodes = source.getJSONArray("nodes");
                    for (int j = 0; j < nodes.length(); j++) valid.add(source.getString("id") + ":" + nodes.getJSONObject(j).getString("id"));
                }
                DELAYS.keySet().retainAll(valid);
            } catch (Exception invalid) { DELAYS.clear(); }
            return true;
        }
        prefs().edit().putString("sources", previousSources).putString("selected", previousSelected).commit();
        return false;
    }

    private static void cancelAuto() { AndroidUtilities.cancelRunOnUIThread(AUTO); autoScheduled = false; }

    public static void setAutomatic(boolean value) {
        prefs().edit().putBoolean("automatic", value).apply();
        cancelAuto();
        if (!value && !enabled()) disable(false);
        evaluate(); notifyChanged();
    }

    public static void setAutoUpdate(boolean value) {
        prefs().edit().putBoolean("auto_update", value).apply(); scheduleRefresh(); notifyChanged();
    }

    public static void setIntervalHours(int hours) {
        if (hours < 1 || hours > 168) return;
        prefs().edit().putInt("interval", hours).apply(); scheduleRefresh(); notifyChanged();
    }

    public static void setAutoDelaySeconds(int seconds) {
        if (seconds < 1 || seconds > 300) return;
        prefs().edit().putInt("auto_delay", seconds).apply();
        cancelAuto(); evaluate(); notifyChanged();
    }

    public static void setWebviews(boolean value) {
        if (value && !UnigramXrayWebViews.supported()) { status("webview_unsupported"); return; }
        prefs().edit().putBoolean("webviews", value).apply();
        UnigramXrayWebViews.changed(); notifyChanged();
    }

    public static void setEnabled(boolean value) {
        if (value) {
            prefs().edit().putBoolean("enabled", true).apply(); launch(true);
        } else {
            prefs().edit().putBoolean("enabled", false).apply();
            disable(true);
            evaluate();
        }
    }

    private static JSONObject selectedNode() {
        return node(selected);
    }

    private static JSONObject node(String key) {
        try {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject source = sources.getJSONObject(i);
                JSONArray nodes = source.getJSONArray("nodes");
                for (int j = 0; j < nodes.length(); j++) {
                    JSONObject node = nodes.getJSONObject(j);
                    if ((source.getString("id") + ":" + node.getString("id")).equals(key)) return UnigramXrayConfig.effectiveNode(source, node);
                }
            }
        } catch (Exception invalid) { return null; }
        return null;
    }

    public static void select(String key) {
        String previous = selected; selected = key;
        if (selectedNode() == null || !save()) { selected = previous; status("storage_failed"); return; }
        if (active() || enabled() || starting) { disable(false); launch(true); }
        else status("ready");
    }

    private static void ensureSelection() throws Exception {
        if (selectedNode() != null) return;
        if (sources.length() == 0) { selected = ""; return; }
        JSONObject source = sources.getJSONObject(0);
        selected = source.getString("id") + ":" + source.getJSONArray("nodes").getJSONObject(0).getString("id");
    }

    private static void launch(boolean manual) {
        if (testing) { pendingLaunch = manual ? 1 : 2; return; }
        if (starting || route != null || !UnigramDeviceProfile.isReady()) return;
        JSONObject node = selectedNode();
        if (node == null) { status("no_nodes"); return; }
        starting = true;
        int token = ++epoch;
        status("starting");
        WORK.execute(() -> {
            Route candidate = null;
            JSONObject configuration = null;
            try {
                for (int attempt = 0; attempt < 3; attempt++) {
                    if (token != epoch) return;
                    JSONArray ports = UnigramXrayCore.invoke("getFreePorts", new JSONObject().put("count", 2)).getJSONArray("ports");
                    candidate = new Route(ports.getInt(0), ports.getInt(1));
                    try {
                        UnigramXrayCore.networkChanged();
                        configuration = UnigramXrayConfig.configuration(node, candidate.socks, candidate.http, candidate.user, candidate.password);
                        UnigramXrayCore.invoke("runXray", new JSONObject().put("xrayJson",
                                configuration.toString()));
                        break;
                    } catch (Exception failure) {
                        UnigramXrayCore.stop(); candidate = null;
                    }
                }
                if (candidate == null) throw new IOException("Core startup failed");
                if (token != epoch) { UnigramXrayCore.stop(); return; }
                Route ready = candidate;
                JSONObject readyConfiguration = configuration;
                AndroidUtilities.runOnUIThread(() -> {
                    if (token != epoch) return;
                    starting = false;
                    if (!manual && (!automatic() || !shouldActivate())) {
                        disable(false); return;
                    }
                    if (!install(ready)) { disable(false); status("storage_failed"); return; }
                    route = ready;
                    runningConfiguration = readyConfiguration;
                    UnigramXrayWebViews.changed();
                    status(manual ? "on" : "auto_on");
                });
            } catch (Exception | LinkageError failure) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (token != epoch) return;
                    starting = false; retryAt = SystemClock.elapsedRealtime() + RETRY_DELAY;
                    status("start_failed"); evaluate();
                });
            }
        });
    }

    private static boolean install(Route value) {
        try {
            SharedPreferences main = MessagesController.getGlobalMainSettings();
            if (!prefs().contains("previous")) {
                JSONObject previous = new JSONObject();
                previous.put("proxy_type", ProxySettings.typeToInt(ProxySettings.fromSharedPreferences(main).getType()));
                for (String key : PROXY_STRINGS) previous.put(key, main.getString(key, ""));
                for (String key : PROXY_FLAGS) previous.put(key, main.getBoolean(key, false));
                previous.put("rotation", SharedConfig.proxyRotationEnabled);
                previous.put("proxy_port", main.getInt("proxy_port", 1080));
                if (!prefs().edit().putString("previous", previous.toString()).commit()) return false;
            }
            if (!prefs().edit().putString("owner", value.user).putInt("owner_port", value.socks)
                    .putString("owner_password", value.password).commit()) return false;
            applying = true;
            try {
                if (!main.edit().putString("proxy_ip", "127.0.0.1").putInt("proxy_port", value.socks)

                        .putInt("proxy_type", ProxySettings.typeToInt(ProxySettings.Type.SOCKS5))
                        .putString("proxy_user", value.user).putString("proxy_pass", value.password).putString("proxy_secret", "")
                        .putBoolean("proxy_enabled", true).putBoolean("proxy_enabled_calls", true).commit()) return false;
                SharedConfig.proxyRotationEnabled = false;
                SharedConfig.saveConfig();
                ProxySettings settings = ProxySettings.builder().setAddress("127.0.0.1").setPort(value.socks)
                        .setUser(value.user).setPassword(value.password).build();
                SharedConfig.currentProxy = new SharedConfig.ProxyInfo(settings);
                ConnectionsManager.setProxySettings(true, settings);
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
            } finally { applying = false; }
            return true;
        } catch (Exception failure) { return false; }
    }

    private static void restore() {
        if (!prefs().contains("previous")) return;
        SharedPreferences main = MessagesController.getGlobalMainSettings();
        try {
            if (main.getBoolean("proxy_enabled", false)
                    && main.getString("proxy_user", "").equals(prefs().getString("owner", ""))
                    && main.getInt("proxy_port", 0) == prefs().getInt("owner_port", -1)
                    && main.getString("proxy_pass", "").equals(prefs().getString("owner_password", ""))
                    && main.getString("proxy_secret", "").isEmpty()
                    && main.getString("proxy_ip", "").equals("127.0.0.1")) {
                JSONObject previous = new JSONObject(prefs().getString("previous", "{}"));
                SharedPreferences.Editor edit = main.edit();
                for (String key : PROXY_STRINGS) edit.putString(key, previous.getString(key));
                for (String key : PROXY_FLAGS) edit.putBoolean(key, previous.getBoolean(key));
                edit.putInt("proxy_port", previous.getInt("proxy_port"));
                edit.putInt("proxy_type", previous.optInt("proxy_type", ProxySettings.typeToInt(
                        previous.getString("proxy_secret").isEmpty() ? ProxySettings.Type.SOCKS5 : ProxySettings.Type.MTPROTO)));
                if (!edit.commit()) { status = "storage_failed"; return; }
                SharedConfig.proxyRotationEnabled = previous.getBoolean("rotation");
                SharedConfig.saveConfig();
                ProxySettings restored = ProxySettings.fromSharedPreferences(main);
                SharedConfig.currentProxy = previous.getString("proxy_ip").isEmpty() ? null : new SharedConfig.ProxyInfo(restored);
                applying = true;
                try {
                    ConnectionsManager.setProxySettings(previous.getBoolean("proxy_enabled"), restored);
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
                } finally { applying = false; }
            }
            prefs().edit().remove("previous").remove("owner").remove("owner_port").remove("owner_password").commit();
        } catch (Exception invalid) { status = "storage_failed"; }
    }

    private static void disable(boolean resetCooldown) {
        ++epoch; starting = false; route = null;
        runningConfiguration = null; pendingLaunch = 0;
        UnigramXrayWebViews.changed();
        cancelAuto();
        cancelUpdate();
        restore();
        WORK.execute(() -> { try { UnigramXrayCore.stop(); } catch (Exception | LinkageError ignored) {} });
        retryAt = resetCooldown ? 0 : SystemClock.elapsedRealtime() + RETRY_DELAY;
        status("off");
    }

    private static boolean shouldActivate() {
        if (!UnigramDeviceProfile.isReady() || !ApplicationLoader.isNetworkOnline()) return false;
        boolean pending = false;
        for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
            if (!UserConfig.getInstance(slot).isClientActivated() && slot != UserConfig.selectedAccount) continue;
            int state = ConnectionsManager.getInstance(slot).getConnectionState();
            if (state == ConnectionsManager.ConnectionStateConnected || state == ConnectionsManager.ConnectionStateUpdating) return false;
            pending |= state == ConnectionsManager.ConnectionStateConnecting || state == ConnectionsManager.ConnectionStateConnectingToProxy;
        }
        return pending;
    }

    private static void evaluate() {
        if (testing) { cancelAuto(); return; }
        if (enabled() && !active() && !starting && SystemClock.elapsedRealtime() >= retryAt) {
            for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
                if (UserConfig.getInstance(slot).isClientActivated() || slot == UserConfig.selectedAccount) { launch(true); return; }
            }
        }
        if (!automatic() || enabled() || active() || starting || !shouldActivate()) {
            cancelAuto(); return;
        }
        if (autoScheduled) return;
        autoScheduled = true;
        AndroidUtilities.runOnUIThread(AUTO, Math.max(autoDelaySeconds() * 1000L, retryAt - SystemClock.elapsedRealtime()));
    }

    public static void networkChanged() {
        if (!initialized) return;
        if (active()) WORK.execute(() -> {
            try { if (route != null) UnigramXrayCore.networkChanged(); } catch (Exception | LinkageError ignored) {}
        });
        evaluate();
    }

    @Override public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.proxySettingsChanged && applying) return;
        if (id == NotificationCenter.proxySettingsChanged && !applying && (route != null || starting)) {
            Route current = route;
            SharedPreferences main = MessagesController.getGlobalMainSettings();
            if (current == null || !main.getBoolean("proxy_enabled", false)
                    || !current.user.equals(main.getString("proxy_user", ""))
                    || main.getInt("proxy_port", 0) != current.socks
                    || !main.getString("proxy_pass", "").equals(current.password)
                    || !main.getString("proxy_secret", "").isEmpty()
                    || !main.getString("proxy_ip", "").equals("127.0.0.1")) {
                setEnabled(false);
            }
        }
        evaluate();
    }

    public static OkHttpClient.Builder httpRoute(OkHttpClient.Builder builder) {
        Route value = route;
        if (value == null) return builder;
        return builder.proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", value.http)))
                .proxyAuthenticator(value.authenticator);
    }

    public static void add(String input) {
        if (updating || testing || sources.length() >= 8) { status("busy"); return; }
        String value = input.trim();
        HttpUrl url = HttpUrl.parse(value);
        if (value.startsWith("https://") && validUrl(url)) updateSource(null, value, true);
        else if (value.startsWith("http://") || value.startsWith("https://")) status("invalid_url");
        else updateSource(null, value, false);
    }

    private static boolean validUrl(HttpUrl url) {
        return url != null && url.isHttps() && !url.host().isEmpty() && url.username().isEmpty() && url.password().isEmpty() && url.fragment() == null;
    }

    public static String sourceUrl(String id) {
        try { for (int i = 0; i < sources.length(); i++) if (sources.getJSONObject(i).getString("id").equals(id)) return sources.getJSONObject(i).optString("url"); }
        catch (Exception invalid) {}
        return "";
    }

    public static void updateSourceUrl(String id, String input) {
        if (busy()) { status("busy"); return; }
        String value = input.trim();
        if (!validUrl(HttpUrl.parse(value)) || value.getBytes(StandardCharsets.UTF_8).length > UnigramXrayConfig.MAX_BYTES) { status("invalid_url"); return; }
        try {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject source = sources.getJSONObject(i);
                if (!source.getString("id").equals(id)) continue;
                JSONObject updated = new JSONObject(source.toString()); updated.remove("etag");
                updateSource(updated, value, true); return;
            }
        } catch (Exception invalid) { status("storage_failed"); }
    }

    public static void refresh(boolean manual) {
        if (updating || testing) { if (!manual) scheduleRefresh(); return; }
        if (manual) {
            refreshQueue.clear();
            try {
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject source = sources.getJSONObject(i);
                    if (!source.optString("url").isEmpty()) refreshQueue.add(source.getString("id"));
                }
            } catch (Exception invalid) { status("invalid_data"); return; }
            if (nextRefresh()) return;
            status("up_to_date"); return;
        }
        long now = System.currentTimeMillis();
        try {
            refreshQueue.clear();
            for (int i = 0; i < sources.length(); i++) {
                JSONObject source = sources.getJSONObject(i);
                if (source.optString("url").isEmpty()) continue;
                long due = Math.max(source.optLong("retry"), source.optLong("checked") + intervalHours() * 3600000L);
                if (now >= due) refreshQueue.add(source.getString("id"));
            }
            if (nextRefresh()) return;
        } catch (Exception invalid) { status("invalid_data"); }
        if (manual) status("up_to_date");
        scheduleRefresh();
    }

    private static boolean nextRefresh() {
        while (!refreshQueue.isEmpty()) {
            String id = refreshQueue.remove();
            try {
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject source = sources.getJSONObject(i);
                    if (id.equals(source.getString("id"))) { updateSource(source, source.getString("url"), true); return true; }
                }
            } catch (Exception invalid) { status("invalid_data"); }
        }
        return false;
    }

    private static void deferSource(JSONObject source) {
        if (source == null) return;
        try {
            String id = source.getString("id");
            for (int i = 0; i < sources.length(); i++) if (sources.getJSONObject(i).getString("id").equals(id)) {
                source = sources.getJSONObject(i); break;
            }
            int failures = Math.min(6, source.optInt("failures") + 1);
            source.put("failures", failures).put("retry", System.currentTimeMillis()
                    + Math.min(6 * 3600000L, (15 * 60000L) << (failures - 1)));
            save();
        } catch (Exception invalid) { status("storage_failed"); }
    }

    private static void scheduleRefresh() {
        AndroidUtilities.cancelRunOnUIThread(REFRESH);
        if (!autoUpdate()) return;
        long next = Long.MAX_VALUE;
        try {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject source = sources.getJSONObject(i);
                if (!source.optString("url").isEmpty()) next = Math.min(next,
                        Math.max(source.optLong("retry"), source.optLong("checked") + intervalHours() * 3600000L));
            }
        } catch (Exception invalid) { return; }
        if (next != Long.MAX_VALUE) AndroidUtilities.runOnUIThread(REFRESH, Math.max(60000, next - System.currentTimeMillis()));
    }

    private static void updateSource(JSONObject previous, String input, boolean remote) {
        updating = true;
        int token = ++updateEpoch;
        status("updating");
        WORK.execute(() -> {
            try {
                if (token != updateEpoch) return;
                JSONObject source = previous == null ? new JSONObject().put("id", UUID.randomUUID().toString()) : new JSONObject(previous.toString());
                String text = input;
                if (remote) {
                    UnigramNetworkPurpose purpose = UnigramNetworkPurpose.PROXY_SUBSCRIPTION;
                    if (!UnigramNetworkGateway.evaluateAttempt(new UnigramNetworkPolicy.Request(UnigramNetworkPolicy.POLICY_VERSION,
                            purpose.wireName(), true, true, true, true, true, false, purpose.endpointClass(), true,
                            active(), active() ? "proxy" : "direct", false)).allowed()) throw new IOException("Network policy denied");
                    Request.Builder request = new Request.Builder().url(input).header("Accept", "text/plain, application/json");
                    String etag = UnigramXrayConfig.revalidationEtag(source);
                    boolean conditional = !etag.isEmpty();
                    if (conditional) request.header("If-None-Match", etag);
                    OkHttpClient client = httpRoute(SUBSCRIPTION_HTTP.newBuilder()).build();
                    Call call = client.newCall(request.build()); activeCall = call;
                    if (token != updateEpoch) { call.cancel(); return; }
                    try (Response response = call.execute()) {
                        if (response.code() == 304 && conditional) text = null;
                        else {
                            if (response.code() != 200 || response.body() == null) throw new IOException("Subscription request failed");
                            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                            try (InputStream stream = response.body().byteStream()) {
                                byte[] buffer = new byte[8192];
                                for (int count; (count = stream.read(buffer)) != -1;) {
                                    if (bytes.size() + count > UnigramXrayConfig.MAX_BYTES) throw new IOException("Subscription too large");
                                    bytes.write(buffer, 0, count);
                                }
                            }
                            text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                            source.put("etag", response.header("ETag", ""));
                        }
                    } finally { activeCall = null; }
                }
                if (token != updateEpoch) return;
                if (text != null) {
                    if (text.getBytes(StandardCharsets.UTF_8).length > UnigramXrayConfig.MAX_BYTES) throw new IOException("Subscription too large");
                    int received = UnigramXrayConfig.inputNodeCount(text);
                    if (received > UnigramXrayConfig.MAX_NODES) throw new IOException("Too many nodes");
                    JSONArray nodes = UnigramXrayConfig.nodes(UnigramXrayCore.invoke("convertShareLinksToXrayJson", new JSONObject().put("text", text)));
                    source.put("nodes", nodes).put("received", Math.max(received, nodes.length()))
                            .put("projectionVersion", UnigramXrayConfig.PROJECTION_VERSION);
                    UnigramXrayConfig.preserveOverrides(previous, source);
                }
                source.put("url", remote ? input : "").put("checked", System.currentTimeMillis()).put("retry", 0).put("failures", 0);
                AndroidUtilities.runOnUIThread(() -> {
                    if (token != updateEpoch) return;
                    updating = false;
                    String before = selected;
                    JSONArray oldSources = sources;
                    try {
                        JSONArray next = new JSONArray();
                        for (int i = 0; i < sources.length(); i++) {
                            JSONObject item = sources.getJSONObject(i);
                            next.put(item.getString("id").equals(source.getString("id")) ? source : item);
                        }
                        if (previous == null) next.put(source);
                        sources = next; ensureSelection();
                        if (!save()) throw new IOException("Storage unavailable");
                        status("updated");
                        if (!before.equals(selected) && (active() || enabled())) { disable(false); launch(true); }
                    } catch (Exception failure) {
                        sources = oldSources; selected = before;
                        deferSource(previous); status("storage_failed");
                    }
                    if (!nextRefresh()) scheduleRefresh();
                });
            } catch (Exception | LinkageError failure) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (token != updateEpoch) return;
                    updating = false;
                    deferSource(previous);
                    status("update_failed"); if (!nextRefresh()) scheduleRefresh();
                });
            }
        });
    }

    public static void cancelUpdate() {
        ++probeEpoch;
        ++updateEpoch; updating = false;
        refreshQueue.clear();
        Call call = activeCall; if (call != null) call.cancel();
        status("cancelled"); scheduleRefresh();
    }

    public static String editText(String key) {
        try {
            JSONObject value = node(key);
            if (value == null) return "";
            JSONObject outbound = new JSONObject(value.getJSONObject("outbound").toString()).put("tag", value.getString("name"));
            return new JSONObject().put("outbounds", new JSONArray().put(outbound)).toString(2);
        } catch (Exception invalid) { return ""; }
    }

    private static void saveOverride(String key, JSONObject value) {
        JSONArray old = sources;
        try {
            JSONArray next = new JSONArray(sources.toString());
            for (int i = 0; i < next.length(); i++) {
                JSONObject source = next.getJSONObject(i);
                JSONArray nodes = source.getJSONArray("nodes");
                for (int j = 0; j < nodes.length(); j++) {
                    String id = nodes.getJSONObject(j).getString("id");
                    if (!(source.getString("id") + ":" + id).equals(key)) continue;
                    JSONObject overrides = source.optJSONObject("overrides");
                    if (overrides == null) overrides = new JSONObject();
                    if (value == null) overrides.remove(id); else overrides.put(id, value);
                    source.put("overrides", overrides); sources = next;
                    if (!save()) { sources = old; status("storage_failed"); return; }
                    DELAYS.remove(key);
                    boolean restart = selected.equals(key) && (active() || starting);
                    status("edited");
                    if (restart) { disable(false); launch(true); }
                    return;
                }
            }
            status("edit_failed");
        } catch (Exception invalid) { sources = old; status("storage_failed"); }
    }

    public static void resetEdit(String key) {
        if (busy()) { status("busy"); return; }
        saveOverride(key, null);
    }

    public static void edit(String key, String text) {
        if (busy() || node(key) == null) { status("busy"); return; }
        try {
            if (text.getBytes(StandardCharsets.UTF_8).length > UnigramXrayConfig.MAX_BYTES) throw new IOException("Node too large");
            JSONArray projected = UnigramXrayConfig.nodes(new JSONObject(text));
            if (projected.length() != 1) throw new IOException("Expected one node");
            JSONObject value = projected.getJSONObject(0);
            JSONObject outbound = value.getJSONObject("outbound").put("tag", value.getString("name"));
            String safeInput = new JSONObject().put("outbounds", new JSONArray().put(outbound)).toString();
            updating = true;
            int token = ++updateEpoch;
            status("updating");
            WORK.execute(() -> {
                JSONObject result = null;
                try {
                    if (token != updateEpoch) return;
                    JSONArray nodes = UnigramXrayConfig.nodes(UnigramXrayCore.invoke("convertShareLinksToXrayJson", new JSONObject().put("text", safeInput)));
                    if (nodes.length() == 1) result = nodes.getJSONObject(0);
                } catch (Exception | LinkageError ignored) {}
                JSONObject ready = result;
                AndroidUtilities.runOnUIThread(() -> {
                    if (token != updateEpoch) return;
                    updating = false;
                    if (ready == null) status("edit_failed"); else saveOverride(key, ready);
                });
            });
        } catch (Exception invalid) { status("edit_failed"); }
    }

    public static void checkNodes(String key) {
        if (busy()) { status("busy"); return; }
        ArrayList<String> keys = new ArrayList<>();
        JSONArray configs = new JSONArray();
        try {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject source = sources.getJSONObject(i);
                JSONArray nodes = source.getJSONArray("nodes");
                for (int j = 0; j < nodes.length(); j++) {
                    JSONObject original = nodes.getJSONObject(j);
                    String current = source.getString("id") + ":" + original.getString("id");
                    if (key != null && !key.isEmpty() && !key.equals(current)) continue;
                    JSONObject value = UnigramXrayConfig.effectiveNode(source, original);
                    String config = new JSONObject().put("log", new JSONObject().put("loglevel", "none"))
                            .put("outbounds", new JSONArray().put(value.getJSONObject("outbound"))).toString();
                    configs.put(new JSONObject().put("xrayJson", config)); keys.add(current);
                }
            }
            if (keys.isEmpty()) { status("no_nodes"); return; }
            UnigramNetworkPurpose purpose = UnigramNetworkPurpose.PROXY_SUBSCRIPTION;
            if (!UnigramNetworkGateway.evaluateAttempt(new UnigramNetworkPolicy.Request(UnigramNetworkPolicy.POLICY_VERSION,
                    purpose.wireName(), true, true, true, true, true, false, purpose.endpointClass(), true,
                    true, "proxy", false)).allowed()) { status("check_failed"); return; }
        } catch (Exception invalid) { status("check_failed"); return; }
        for (String current : keys) DELAYS.put(current, -3);
        int token = ++probeEpoch, life = epoch;
        boolean wasActive = active();
        JSONObject restoreConfiguration = runningConfiguration;
        testing = true; cancelAuto(); status("checking");
        WORK.execute(() -> {
            long started = SystemClock.elapsedRealtime();
            boolean accepted = true, resumed = true, paused = false, networkPrepared = false;
            int completed = 0;
            try {
                if (token == probeEpoch && life == epoch) {
                    if (wasActive) { paused = true; UnigramXrayCore.stop(); }
                    networkPrepared = true;
                    UnigramXrayCore.networkChanged();
                }
                for (int offset = 0; offset < configs.length(); offset += 5) {
                    if (token != probeEpoch || life != epoch || SystemClock.elapsedRealtime() - started >= 60000) break;
                    JSONArray batch = new JSONArray();
                    for (int i = offset; i < Math.min(offset + 5, configs.length()); i++) batch.put(configs.get(i));
                    JSONArray results = UnigramXrayCore.invoke("pingBatch", new JSONObject().put("configs", batch)
                            .put("timeout", 3).put("url", "https://cp.cloudflare.com/")).getJSONArray("results");
                    if (results.length() != batch.length()) throw new IOException("Invalid test result");
                    ArrayList<Integer> delays = new ArrayList<>();
                    for (int i = 0; i < results.length(); i++) {
                        JSONObject result = results.getJSONObject(i);
                        delays.add(result.optBoolean("success") ? Math.max(0, result.optInt("delay")) : result.optInt("delay") == 11000 ? -2 : -1);
                    }
                    int first = offset;
                    completed += results.length();
                    AndroidUtilities.runOnUIThread(() -> {
                        if (token != probeEpoch || life != epoch) return;
                        for (int i = 0; i < delays.size(); i++) DELAYS.put(keys.get(first + i), delays.get(i));
                        notifyChanged();
                    });
                }
            } catch (Exception | LinkageError failure) { accepted = false; }
            finally {
                try {
                    if (paused && life == epoch) {
                        UnigramXrayCore.networkChanged();
                        UnigramXrayCore.invoke("runXray", new JSONObject().put("xrayJson", restoreConfiguration.toString()));
                    } else if (networkPrepared && !wasActive && life == epoch) libXray.LibXray.resetDNS();
                } catch (Exception | LinkageError failure) { resumed = false; }
            }
            boolean ok = accepted, restored = resumed;
            int count = completed;
            AndroidUtilities.runOnUIThread(() -> {
                testing = false;
                for (String current : keys) if (Integer.valueOf(-3).equals(DELAYS.get(current))) DELAYS.remove(current);
                int pending = pendingLaunch; pendingLaunch = 0;
                if (life == epoch && !restored) { disable(false); status("start_failed"); }
                else if (token == probeEpoch) status(!ok ? "check_failed" : count == keys.size() ? "checked" : "check_partial");
                else notifyChanged();
                if (pending != 0) launch(pending == 1);
                else if (enabled() && !active()) launch(true);
                evaluate(); scheduleRefresh();
            });
        });
    }

    public static void remove(String id) {
        cancelUpdate();
        try {
            JSONArray next = new JSONArray();
            for (int i = 0; i < sources.length(); i++) if (!sources.getJSONObject(i).getString("id").equals(id)) next.put(sources.getJSONObject(i));
            String before = selected; JSONArray old = sources;
            sources = next; ensureSelection();
            if (!save()) { sources = old; selected = before; status("storage_failed"); return; }
            if (!before.equals(selected) && (active() || starting)) { disable(false); if (selectedNode() != null) launch(true); }
            status("removed"); scheduleRefresh();
        } catch (Exception invalid) { status("storage_failed"); }
    }
}
