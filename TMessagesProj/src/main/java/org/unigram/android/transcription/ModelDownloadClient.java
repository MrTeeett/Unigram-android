package org.unigram.android.transcription;

import org.unigram.android.network.UnigramNetworkGateway;
import org.unigram.shared.contracts.UnigramNetworkPolicy;
import org.unigram.shared.contracts.UnigramNetworkPurpose;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.utils.proxy.ProxySettings;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

final class ModelDownloadClient {
    static final class RouteException extends IOException {}

    private ModelDownloadClient() {}

    static OkHttpClient create() throws IOException {
        boolean proxyEnabled = MessagesController.getGlobalMainSettings().getBoolean("proxy_enabled", false);
        Proxy proxy = Proxy.NO_PROXY;
        if (proxyEnabled && !org.unigram.android.proxy.UnigramXray.active()) {
            ProxySettings selected = SharedConfig.currentProxy == null ? null : SharedConfig.currentProxy.settings;
            if (selected == null || selected.getType() != ProxySettings.Type.SOCKS5 || !selected.isValid()
                    || !selected.getUser().isEmpty() || !selected.getPassword().isEmpty()) {
                throw new RouteException();
            }
            proxy = new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(selected.getAddress(), selected.getPort()));
        }
        final Proxy selectedRoute = proxy;
        return org.unigram.android.proxy.UnigramXray.httpRoute(new OkHttpClient.Builder().proxy(proxy))
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.MINUTES)
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    for (int redirects = 0; redirects <= 5; redirects++) {
                        HttpUrl url = request.url();
                        String host = url.host();
                        if (!url.isHttps() || url.port() != 443 || !url.username().isEmpty()
                                || !url.password().isEmpty() || !(host.equals("huggingface.co")
                                || host.endsWith(".huggingface.co") || host.endsWith(".hf.co"))) {
                            throw new IOException("Unexpected model download host");
                        }
                        UnigramNetworkPurpose purpose = UnigramNetworkPurpose.MODEL_DOWNLOAD;
                        if (!UnigramNetworkGateway.evaluate(new UnigramNetworkPolicy.Request(
                                UnigramNetworkPolicy.POLICY_VERSION, purpose.wireName(), true,
                                true, true, false, true, true, purpose.endpointClass(),
                                true, proxyEnabled, org.unigram.android.proxy.UnigramXray.active() || selectedRoute != Proxy.NO_PROXY ? "proxy" : "direct", false)).allowed()) {
                            throw new RouteException();
                        }
                        Response response = chain.proceed(request);
                        if (!response.isRedirect()) return response;
                        String location = response.header("Location");
                        HttpUrl target = location == null ? null : url.resolve(location);
                        response.close();
                        if (target == null) throw new IOException("Missing redirect");
                        request = request.newBuilder().url(target).build();
                    }
                    throw new IOException("Too many model redirects");
                }).build();
    }
}
