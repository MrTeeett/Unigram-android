package org.unigram.android.proxy;

import android.webkit.HttpAuthHandler;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;

import java.util.HashMap;

/** Serializes the app-process WebView override; never changes the Android system proxy. */
public final class UnigramXrayWebViews {
    private static final HashMap<WebView, Runnable> PENDING = new HashMap<>();
    private static String applied = "";
    private static boolean changing, owned, timedOut, uncertain;
    private static int generation;
    private static Runnable timeout;

    private UnigramXrayWebViews() {}

    public static boolean supported() {
        try { return WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE); }
        catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    public static boolean proxied() { return UnigramXray.webRoute() != null; }

    public static void changed() { apply(); }

    public static void load(WebView view, Runnable action) {
        if (changing && timedOut) { view.stopLoading(); return; }
        UnigramXray.Route route = UnigramXray.webRoute();
        String wanted = route == null ? "" : route.webHost + ":" + route.http;
        if (!changing && !uncertain && wanted.equals(applied)) {
            PENDING.remove(view);
            action.run(); return;
        }
        if (PENDING.size() >= 32 && !PENDING.containsKey(view)) { view.stopLoading(); return; }
        PENDING.put(view, action);
        apply();
    }

    public static void forget(WebView view) { PENDING.remove(view); }

    public static void reload(WebView view, Runnable action) {
        if (!PENDING.containsKey(view)) load(view, action);
    }

    public static boolean authenticate(HttpAuthHandler handler, String host, String realm) {
        UnigramXray.Route route = UnigramXray.webRoute();
        // Chromium exposes the challenge host without its port. A per-route
        // random .localhost hostname distinguishes our proxy from origin auth.
        if (route == null || !route.webHost.equalsIgnoreCase(host) || !"proxy".equals(realm)) return false;
        handler.proceed(route.user, route.password);
        return true;
    }

    private static void apply() {
        if (changing) return;
        UnigramXray.Route route = UnigramXray.webRoute();
        String wanted = route == null ? "" : route.webHost + ":" + route.http;
        if (!uncertain && wanted.equals(applied)) { flush(); return; }
        if (route == null && !owned && !uncertain) { applied = ""; flush(); return; }
        if (!supported()) { fail(); return; }
        changing = true; timedOut = false; uncertain = true;
        int token = ++generation;
        timeout = () -> { if (changing && token == generation) { timedOut = true; fail(); } };
        AndroidUtilities.runOnUIThread(timeout, 10000);
        Runnable done = () -> {
            if (token != generation) return;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            changing = false; timedOut = false; uncertain = false; applied = wanted; owned = !wanted.isEmpty();
            apply();
        };
        try {
            if (route == null) ProxyController.getInstance().clearProxyOverride(AndroidUtilities::runOnUIThread, done);
            else ProxyController.getInstance().setProxyOverride(new ProxyConfig.Builder()
                    .addProxyRule("http://" + route.webHost + ":" + route.http).removeImplicitRules().build(),
                    AndroidUtilities::runOnUIThread, done);
        } catch (RuntimeException | LinkageError unavailable) {
            AndroidUtilities.cancelRunOnUIThread(timeout);
            changing = false;
            fail();
        }
    }

    private static void flush() {
        for (WebView view : new java.util.ArrayList<>(PENDING.keySet())) {
            if (changing || uncertain) break;
            Runnable action = PENDING.remove(view);
            if (action != null) action.run();
        }
    }

    private static void fail() {
        java.util.ArrayList<WebView> stopped = new java.util.ArrayList<>(PENDING.keySet());
        PENDING.clear();
        for (WebView view : stopped) view.stopLoading();
        Toast.makeText(ApplicationLoader.applicationContext,
                UnigramXrayActivity.label("Не удалось применить прокси WebView. Обновите Android WebView и переоткройте страницу.",
                        "Could not apply the WebView proxy. Update Android WebView and reopen the page."), Toast.LENGTH_LONG).show();
    }
}
