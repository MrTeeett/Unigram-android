package org.unigram.android.updates;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.LaunchActivity;
import org.telegram.utils.proxy.ProxySettings;
import org.unigram.android.network.UnigramNetworkGateway;
import org.unigram.android.proxy.UnigramXray;
import org.unigram.android.settings.UnigramGeneralSettings;
import org.unigram.shared.contracts.UnigramNetworkPolicy;
import org.unigram.shared.contracts.UnigramNetworkPurpose;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** One foreground check for the installation, independent of Telegram accounts. */
public final class UnigramUpdater {
    private static Job active;
    private static UpdateFeed awaitingPermission;
    private static UpdateFeed ready;
    private static UpdateFeed pendingOffer;
    private static PackageInfo installed;

    private UnigramUpdater() {}

    private static Context app() { return ApplicationLoader.applicationContext; }
    private static SharedPreferences prefs() {
        return app().getSharedPreferences("unigram_updates", Context.MODE_PRIVATE);
    }
    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
    public static boolean dev() { return prefs().getBoolean("dev", false); }
    public static boolean automatic() { return prefs().getBoolean("automatic", true); }

    public static void setDev(boolean dev) {
        if (dev == dev()) return;
        if (active != null) active.cancel();
        ready = awaitingPermission = pendingOffer = null;
        prefs().edit().putBoolean("dev", dev).remove("last").apply();
    }

    public static void setAutomatic(boolean value) {
        prefs().edit().putBoolean("automatic", value).apply();
        if (!value) pendingOffer = null;
        if (!value && active != null && !active.manual) active.cancel();
    }

    private static PackageInfo current() {
        if (installed == null) {
            try {
                installed = app().getPackageManager().getPackageInfo(app().getPackageName(), 0);
                int staged = prefs().getInt("staged", 0);
                if (staged > 0 && staged <= code(installed)) {
                    Utilities.globalQueue.postRunnable(() -> clearInstalledApk(staged));
                }
            } catch (PackageManager.NameNotFoundException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
        return installed;
    }

    private static long code(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    public static String version() {
        return current().versionName + " (" + code(current()) + ")";
    }

    private static boolean visible(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed()
                && !ApplicationLoader.mainInterfacePaused && !SharedConfig.appLocked
                && !SharedConfig.isWaitingForPasscodeEnter;
    }

    private static void notice(Activity activity, String text) {
        if (visible(activity)) Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }

    public static void detach(Activity activity) {
        if (active != null && active.owner.get() == activity) active.detach();
    }

    public static void check(Activity activity, boolean manual, Browser.Progress progress) {
        if (!visible(activity)) {
            if (progress != null) progress.end();
            return;
        }
        current();
        if (awaitingPermission != null) {
            UpdateFeed feed = awaitingPermission;
            awaitingPermission = null;
            if (canInstall()) startDownload(activity, feed);
            else notice(activity, label("Установка не разрешена", "Installation permission was denied"));
        } else if (ready != null) {
            install(activity, ready);
        } else if (active != null) {
            active.manual |= manual;
            active.attach(activity);
        } else {
            long now = System.currentTimeMillis();
            boolean due = UpdateFeed.due(now, prefs().getLong("last", 0));
            if (manual || (BuildVars.CHECK_UPDATES && automatic() && due)) {
                pendingOffer = null;
                prefs().edit().putLong("last", now).apply();
                new Job(activity, manual, null, progress).start();
                return;
            } else if (pendingOffer != null && !due) {
                offer(activity, pendingOffer);
            }
        }
        if (progress != null) progress.end();
    }

    private static boolean canInstall() {
        return Build.VERSION.SDK_INT < 26 || app().getPackageManager().canRequestPackageInstalls();
    }

    private static void startDownload(Activity activity, UpdateFeed feed) {
        if (!visible(activity) || feed.dev != dev() || active != null) return;
        if (!canInstall()) {
            awaitingPermission = feed;
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + app().getPackageName())));
            } catch (RuntimeException e) {
                awaitingPermission = null;
                notice(activity, label("Разрешите установку из Unigram в настройках Android",
                        "Allow installation from Unigram in Android settings"));
            }
            return;
        }
        new Job(activity, true, feed, null).start();
    }

    private static File apk() {
        return new File(app().getFilesDir(), "cache/unigram-update.apk");
    }

    private static synchronized void clearInstalledApk(int staged) {
        if (prefs().getInt("staged", 0) == staged && (!apk().exists() || apk().delete())) {
            prefs().edit().remove("staged").apply();
        }
    }

    private static synchronized void stage(File part, int build) throws IOException {
        if (!part.renameTo(apk())) throw new IOException("Cannot stage APK");
        prefs().edit().putInt("staged", build).apply();
    }

    private static void install(Activity activity, UpdateFeed feed) {
        if (!visible(activity) || feed.dev != dev()) return;
        ready = null;
        try {
            Uri uri = FileProvider.getUriForFile(activity, app().getPackageName() + ".provider", apk());
            activity.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException e) {
            notice(activity, label("Не удалось открыть установщик Android", "Could not open the Android installer"));
        }
    }

    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) return info.signingInfo.getApkContentsSigners();
        return info.signatures;
    }

    private static void verifyApk(File file, UpdateFeed feed) throws IOException {
        PackageManager pm = app().getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo candidate = pm.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        if (candidate == null || !app().getPackageName().equals(candidate.packageName)
                || code(candidate) != feed.build || code(candidate) <= code(current())
                || !feed.version.equals(candidate.versionName)) {
            throw new IOException("Wrong APK");
        }
        try {
            Signature[] own = signers(pm.getPackageInfo(app().getPackageName(), flags));
            if (own == null || own.length == 0 || !Arrays.equals(own, signers(candidate))) {
                throw new IOException("Wrong signer");
            }
        } catch (PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
    }

    private static final class Job {
        WeakReference<Activity> owner;
        final boolean channel = dev();
        final UpdateFeed download;
        Browser.Progress progress;
        int percent;
        boolean manual;
        volatile boolean cancelled;
        volatile Call call;
        AlertDialog dialog;

        Job(Activity activity, boolean manual, UpdateFeed download, Browser.Progress progress) {
            this.owner = new WeakReference<>(activity);
            this.manual = manual;
            this.download = download;
            this.progress = progress;
        }

        void start() {
            active = this;
            attach(owner.get());
            new Thread(this::run, "Unigram update").start();
        }

        void detach() {
            owner.clear();
            if (dialog != null) {
                dialog.dismiss();
                dialog = null;
            }
            if (progress != null) {
                if (!cancelled) progress.end();
                progress = null;
            }
        }

        void attach(Activity activity) {
            if (owner.get() != activity) {
                detach();
                owner = new WeakReference<>(activity);
            }
            if (!manual || dialog != null || cancelled) return;
            if (progress != null) {
                progress.init();
                progress.onCancel(this::cancel);
            } else {
                dialog = new AlertDialog(owner.get(), download == null
                        ? AlertDialog.ALERT_TYPE_SPINNER : AlertDialog.ALERT_TYPE_LOADING);
                if (download != null) {
                    dialog.setMessage(label("Загрузка Unigram ", "Downloading Unigram ") + download.version);
                    dialog.setNegativeButton(label("Отмена", "Cancel"), (d, i) -> cancel());
                }
                dialog.setOnCancelListener(d -> cancel());
                dialog.show();
                if (download != null) dialog.setProgress(percent);
            }
        }

        void cancel() {
            cancelled = true;
            Call request = call;
            if (request != null) request.cancel();
            if (active == this) active = null;
            detach();
        }

        private Response fetch(String url) throws IOException {
            boolean proxyOnly = MessagesController.getGlobalMainSettings().getBoolean("proxy_enabled", false);
            Proxy proxy = Proxy.NO_PROXY;
            if (proxyOnly && !UnigramXray.active()) {
                ProxySettings selected = SharedConfig.currentProxy == null ? null : SharedConfig.currentProxy.settings;
                if (selected == null || selected.getType() != ProxySettings.Type.SOCKS5 || !selected.isValid()
                        || !selected.getUser().isEmpty() || !selected.getPassword().isEmpty()) {
                    throw new IOException("Unsupported proxy");
                }
                proxy = new Proxy(Proxy.Type.SOCKS,
                        InetSocketAddress.createUnresolved(selected.getAddress(), selected.getPort()));
            }
            OkHttpClient client = UnigramXray.httpRoute(new OkHttpClient.Builder().proxy(proxy))
                    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
                    .callTimeout(download == null ? 20 : 1800, TimeUnit.SECONDS).build();
            HttpUrl endpoint = HttpUrl.get(url);
            for (int i = 0; i <= 5 && endpoint != null && !cancelled; i++) {
                UnigramNetworkPurpose purpose = UnigramNetworkPurpose.UPDATER;
                if (!UpdateFeed.allowed(endpoint.uri()) || !UnigramNetworkGateway.evaluateAttempt(
                        new UnigramNetworkPolicy.Request(UnigramNetworkPolicy.POLICY_VERSION, purpose.wireName(),
                                true, true, manual, false, false, false, purpose.endpointClass(), true,
                                proxyOnly, client.proxy() == Proxy.NO_PROXY ? "direct" : "proxy", false)).allowed()) {
                    throw new IOException("Update route denied");
                }
                call = client.newCall(new Request.Builder().url(endpoint).header("Accept-Encoding", "identity").build());
                if (cancelled) throw new IOException("Cancelled");
                Response response = call.execute();
                if (response.code() == 200 && response.body() != null) return response;
                try (Response close = response) {
                    String location = response.header("Location");
                    if (!response.isRedirect() || location == null) throw new IOException("Update unavailable");
                    endpoint = endpoint.resolve(location);
                }
            }
            throw new IOException("Invalid redirect");
        }

        private UpdateFeed readFeed() throws IOException {
            String id = app().getPackageName();
            try (Response response = fetch(UpdateFeed.manifest(channel, id));
                 InputStream stream = response.body().byteStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = stream.read(buffer)) != -1;) {
                    if (data.size() + n > UpdateFeed.MAX_METADATA) throw new IOException("Oversized metadata");
                    data.write(buffer, 0, n);
                }
                return new UpdateFeed(data.toString(StandardCharsets.UTF_8.name()), channel, id);
            }
        }

        private boolean cached(File file) throws Exception {
            if (!file.isFile() || file.length() != download.size) return false;
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new FileInputStream(file)) {
                byte[] buffer = new byte[65536];
                for (int n; !cancelled && (n = input.read(buffer)) != -1;) hash.update(buffer, 0, n);
            }
            if (cancelled || !Utilities.bytesToHex(hash.digest()).equalsIgnoreCase(download.sha256)) return false;
            verifyApk(file, download);
            return true;
        }

        private void downloadApk() throws Exception {
            File file = apk();
            if (cached(file) || cancelled) return;
            File directory = file.getParentFile();
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cache unavailable");
            File part = File.createTempFile("unigram-", ".apk", directory);
            try {
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                long received = 0;
                int reported = -1;
                try (Response response = fetch(download.url);
                     InputStream stream = response.body().byteStream();
                     FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buffer = new byte[65536];
                    for (int n; (n = stream.read(buffer)) != -1;) {
                        received += n;
                        if (cancelled || received > download.size) throw new IOException("Invalid size");
                        hash.update(buffer, 0, n);
                        out.write(buffer, 0, n);
                        int next = (int) (received * 100 / download.size);
                        if (next != reported) {
                            reported = next;
                            AndroidUtilities.runOnUIThread(() -> {
                                percent = next;
                                if (active == this && dialog != null) dialog.setProgress(next);
                            });
                        }
                    }
                }
                if (cancelled || received != download.size || !Utilities.bytesToHex(hash.digest()).equalsIgnoreCase(download.sha256))
                    throw new IOException("APK checksum mismatch");
                verifyApk(part, download);
                if (!cancelled) stage(part, download.build);
            } finally {
                if (part.exists()) part.delete();
            }
        }

        private void run() {
            try {
                if (download != null) downloadApk();
                UpdateFeed result = download != null ? download : readFeed();
                AndroidUtilities.runOnUIThread(() -> finish(result));
            } catch (Exception failed) {
                AndroidUtilities.runOnUIThread(() -> finish(null));
            }
        }

        private void finish(UpdateFeed result) {
            if (active != this) return;
            active = null;
            Activity activity = owner.get();
            detach();
            if (cancelled || channel != dev()) return;
            if (result == null) {
                if (manual) notice(activity, download == null
                        ? label("Не удалось проверить обновления. Проверьте сеть и доступность канала.",
                                "Update check failed. Check your connection and channel availability.")
                        : label("Не удалось скачать или проверить APK", "Could not download or verify the APK"));
            } else if (download != null) {
                ready = result;
                install(activity, result);
            } else if (result.build <= code(current())) {
                if (manual) notice(activity, label("Установлена последняя версия", "You are up to date"));
            } else {
                offer(activity, result);
            }
        }
    }

    private static void offer(Activity activity, UpdateFeed feed) {
        if (!visible(activity)) {
            pendingOffer = feed;
            return;
        }
        pendingOffer = null;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(label("Обновление Unigram", "Unigram update"))
                .setMessage(version() + " → " + feed.version + " (" + feed.build + ")"
                        + (feed.dev ? " · dev" : "") + "\n" + AndroidUtilities.formatFileSize(feed.size))
                .setPositiveButton(label("Обновить", "Update"), (d, i) -> startDownload(activity, feed))
                .setNegativeButton(label("Позже", "Later"), null);
        if (activity instanceof LaunchActivity) ((LaunchActivity) activity).showAlertDialog(builder);
        else builder.show();
    }
}
