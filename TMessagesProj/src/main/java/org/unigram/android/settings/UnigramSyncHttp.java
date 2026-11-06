package org.unigram.android.settings;

import org.json.JSONObject;
import org.unigram.android.network.UnigramNetworkGateway;
import org.unigram.shared.contracts.UnigramNetworkPolicy;
import org.unigram.shared.contracts.UnigramNetworkPurpose;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.utils.proxy.ProxySettings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

final class UnigramSyncHttp implements AutoCloseable {
    static final class Reply {
        final int status;
        final String etag;
        final JSONObject body;
        Reply(int status, String etag, JSONObject body) { this.status = status; this.etag = etag; this.body = body; }
    }
    private final OkHttpClient client;
    private final JSONObject config;
    private volatile Call active;
    private final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
    private final boolean proxied;
    private final long generation;

    static HttpUrl origin(String value) throws IOException {
        HttpUrl url = HttpUrl.parse(value);
        if (url == null || !url.isHttps() || !url.username().isEmpty() || !url.password().isEmpty()
                || !url.encodedPath().equals("/") || url.query() != null || url.fragment() != null) throw new IOException("An HTTPS server address is required");
        return url;
    }
    UnigramSyncHttp(JSONObject config) throws Exception {
        this(config, UnigramServerSync.policyGeneration());
    }
    UnigramSyncHttp(JSONObject config, long generation) throws Exception {
        this.generation = generation;
        this.config = config;
        origin(config.getString("endpoint"));
        final String pin = config.getString("pin");
        if (!pin.matches("[0-9a-f]{64}")) throw new IOException("A trusted server fingerprint is required");
        X509TrustManager trust = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException { throw new CertificateException(); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                try {
                    if (chain == null || chain.length == 0) throw new CertificateException();
                    chain[0].checkValidity();
                    if (!pin.equals(UnigramSyncWire.hex(UnigramSyncCrypto.hash(chain[0].getPublicKey().getEncoded())))) throw new CertificateException();
                    java.util.List<String> usage = chain[0].getExtendedKeyUsage();
                    if (usage != null && !usage.contains("1.3.6.1.5.5.7.3.1")) throw new CertificateException();
                } catch (Exception failed) { throw new CertificateException("Server identity verification failed"); }
            }
        };
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, new X509TrustManager[]{trust}, null);
        Proxy proxy = Proxy.NO_PROXY;
        proxied = MessagesController.getGlobalMainSettings().getBoolean("proxy_enabled", false);
        if (proxied && !org.unigram.android.proxy.UnigramXray.active()) {
            ProxySettings selected = SharedConfig.currentProxy == null ? null : SharedConfig.currentProxy.settings;
            if (selected == null || selected.getType() != ProxySettings.Type.SOCKS5 || !selected.isValid() || !selected.getUser().isEmpty() || !selected.getPassword().isEmpty()) {
                throw new IOException("The selected proxy cannot carry HTTPS sync traffic");
            }
            proxy = new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(selected.getAddress(), selected.getPort()));
        }
        client = org.unigram.android.proxy.UnigramXray.httpRoute(new OkHttpClient.Builder().protocols(java.util.Collections.singletonList(okhttp3.Protocol.HTTP_1_1)).proxy(proxy).sslSocketFactory(tls.getSocketFactory(), trust))
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build();
    }
    Reply request(String method, String path, JSONObject body, String etag) throws Exception {
        UnigramNetworkPurpose purpose = UnigramNetworkPurpose.SYNC_SERVER;
        if (!UnigramNetworkGateway.evaluateAttempt(new UnigramNetworkPolicy.Request(UnigramNetworkPolicy.POLICY_VERSION,
                purpose.wireName(), true, true, true, true, true, false, purpose.endpointClass(), true,
                proxied, proxied ? "proxy" : "direct", false)).allowed()) throw new IOException("Sync network access is disabled");
        HttpUrl url = origin(config.getString("endpoint")).newBuilder().encodedPath(path).build();
        Request.Builder request = new Request.Builder().url(url).header("Accept", "application/json");
        if (path.startsWith("/v1/profiles/")) {
            request.header("Authorization", "Bearer " + config.getString("token")).header("X-NX-Generation", config.getString("generation"));
        }
        if (etag != null && !etag.isEmpty()) request.header("If-None-Match", etag);
        request.method(method, body == null ? null : RequestBody.create(MediaType.parse("application/json"), UnigramSyncWire.utf8(body.toString())));
        Call call = client.newCall(request.build());
        active = call;
        if (cancelled.get() || generation != UnigramServerSync.policyGeneration()) { call.cancel(); throw new IOException("Sync operation cancelled"); }
        try (Response response = call.execute()) {
            int status = response.code();
            if (status == 304) return new Reply(status, response.header("ETag", ""), null);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (response.body() == null) throw new IOException("Empty sync response");
            try (InputStream input = response.body().byteStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (bytes.size() + count > 2 * 1048576) throw new IOException("Sync response exceeds the size limit");
                    bytes.write(buffer, 0, count);
                }
            }
            JSONObject value;
            try { value = new JSONObject(bytes.toString("UTF-8")); }
            catch (org.json.JSONException malformed) {
                if (status != 200) throw new HttpFailure(status, "sync_failed");
                throw malformed;
            }
            if (status != 200) {
                String code = value.optString("code", "sync_failed");
                if (!java.util.Arrays.asList("unauthorized", "forbidden", "account_revoked", "owner_migration_required", "invitation_expired", "revision_conflict", "operation_conflict", "stale_epoch", "server_reset", "profile_deleted", "not_found", "quota_exceeded", "overloaded", "storage_unavailable").contains(code)) code = "sync_failed";
                throw new HttpFailure(status, code);
            }
            return new Reply(status, response.header("ETag", ""), value);
        } finally { active = null; }
    }
    void watch(String path, Runnable connected, Runnable changed) throws Exception {
        UnigramNetworkPurpose purpose = UnigramNetworkPurpose.SYNC_SERVER;
        if (!UnigramNetworkGateway.evaluateAttempt(new UnigramNetworkPolicy.Request(UnigramNetworkPolicy.POLICY_VERSION,
                purpose.wireName(), true, true, true, true, true, false, purpose.endpointClass(), true,
                proxied, proxied ? "proxy" : "direct", false)).allowed()) throw new IOException("Sync network access is disabled");
        Request request = new Request.Builder().url(origin(config.getString("endpoint")).newBuilder().encodedPath(path).build())
                .header("Accept", "text/event-stream").header("Authorization", "Bearer " + config.getString("token"))
                .header("X-NX-Generation", config.getString("generation")).build();
        Call call = client.newBuilder().readTimeout(65, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build().newCall(request);
        active = call;
        if (cancelled.get() || generation != UnigramServerSync.policyGeneration()) { call.cancel(); throw new IOException("Sync operation cancelled"); }
        try (Response response = call.execute()) {
            if (response.code() != 200 || response.body() == null) throw new HttpFailure(response.code(), "unavailable");
            if (!"text/event-stream".equals(response.header("Content-Type"))) throw new IOException("Invalid event stream");
            connected.run();
            try (InputStream input = response.body().byteStream()) {
                ByteArrayOutputStream line = new ByteArrayOutputStream();
                boolean update = false, data = false;
                for (int value; (value = input.read()) != -1;) {
                    if (value == '\n') {
                        String text = line.toString("UTF-8"); line.reset();
                        if (text.isEmpty()) { if (update && data) changed.run(); update = data = false; }
                        else if (text.equals("event: changed")) update = true;
                        else if (text.startsWith("data: ")) {
                            JSONObject hint = new JSONObject(text.substring(6));
                            if (!hint.getString("etag").matches("\"[0-9a-f]{64}\"")) throw new IOException("Invalid event cursor");
                            data = true;
                        } else if (!text.startsWith(":")) throw new IOException("Invalid event stream");
                    } else {
                        if (line.size() >= 1024) throw new IOException("Event exceeds the size limit");
                        line.write(value);
                    }
                }
            }
        } finally { active = null; }
    }
    void cancel() { cancelled.set(true); Call call = active; if (call != null) call.cancel(); }
    @Override public void close() { cancel(); client.connectionPool().evictAll(); client.dispatcher().executorService().shutdown(); }
    static final class HttpFailure extends IOException {
        final int status;
        final String code;
        HttpFailure(int status, String code) { super("Sync request failed (" + status + ")"); this.status = status; this.code = code; }
    }
}
