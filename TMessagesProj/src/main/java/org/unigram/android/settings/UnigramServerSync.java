package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import org.unigram.android.security.UnigramDeviceProfile;
import org.unigram.android.security.UnigramSecretStore;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;
import org.unigram.shared.contracts.UnigramSyncClient;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class UnigramServerSync {
    private static final long INVITATION_REFRESH_SECONDS = 60;
    public interface Callback { void complete(Result result); }
    public static final class Result {
        public final String message;
        public final String code;
        public final UnigramSettingsFile.Preview preview;
        Result(String message, String code, UnigramSettingsFile.Preview preview) { this.message = message; this.code = code; this.preview = preview; }
    }
    interface Work { Result run() throws Exception; }
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    static volatile UnigramSyncHttp transport;
    private static volatile UnigramSyncHttp eventTransport;
    private static final ExecutorService EVENTS = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean WATCHING = new AtomicBoolean();
    private static final AtomicBoolean SYNC_REQUESTED = new AtomicBoolean(true);
    private static final AtomicBoolean HISTORY_REQUESTED = new AtomicBoolean(true);
    private static final AtomicBoolean TICK_PENDING = new AtomicBoolean();
    private static final AtomicBoolean TICK_REQUESTED = new AtomicBoolean();
    private static volatile long nextHistoryAttempt;
    private static long timerDue = Long.MAX_VALUE;
    private static volatile boolean streamReady;
    private static volatile long retryStream;
    private static volatile int streamSlot = -1;
    private static int streamFailures;
    private static volatile String status = "";
    private static boolean started;
    private static boolean applying;
    private static volatile long nextAttempt;
    private static int failures;
    private static int idleChecks;
    private static Runnable timer;
    private static final AtomicLong POLICY_GENERATION = new AtomicLong();
    private static final String FLAGS = "nx-server-sync-v1";
    private static final UnigramSettingsSync.Platform PLATFORM = UnigramSettingsSync.Platform.ANDROID;

    private static SharedPreferences flags() { return ApplicationLoader.applicationContext.getSharedPreferences(FLAGS, Context.MODE_PRIVATE); }
    static SharedPreferences.OnSharedPreferenceChangeListener importListenerToSkip() { return applying ? listeners : null; }
    static void addEnabledListener(SharedPreferences.OnSharedPreferenceChangeListener listener) { flags().registerOnSharedPreferenceChangeListener(listener); }
    static void removeEnabledListener(SharedPreferences.OnSharedPreferenceChangeListener listener) { flags().unregisterOnSharedPreferenceChangeListener(listener); }
    private static String secret(int slot) throws Exception { return "sync_" + UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(slot)); }
    static JSONObject read(int slot) throws Exception {
        UnigramDeviceProfile.requireReady();
        UnigramSettingsFile.Account captured = UnigramSettingsTransfer.account(slot);
        String value = UnigramSecretStore.get(ApplicationLoader.applicationContext, "sync_" + UnigramSyncWire.accountScope(captured));
        if (value == null) { UnigramServerManagement.clearCache(captured); return null; }
        JSONObject config = new JSONObject(value);
        if (config.getInt("version") != 1 || !UnigramSyncWire.account(config).matches(captured) || !captured.matches(UnigramSettingsTransfer.account(slot))) throw UnigramSyncWire.failed();
        UnigramServerManagement.cache(slot, config);
        return config;
    }
    static void save(int slot, JSONObject config) throws Exception {
        UnigramSettingsFile.Account account = UnigramSyncWire.account(config);
        if (!account.matches(UnigramSettingsTransfer.account(slot))) throw UnigramSyncWire.failed();
        String id = "sync_" + UnigramSyncWire.accountScope(account);
        UnigramSecretStore.put(ApplicationLoader.applicationContext, id, config.toString());
        if (!flags().edit().putBoolean(id, config.optBoolean("enabled", false))
                .putBoolean(id + "_history", config.optBoolean("history_enabled", false)).commit()) throw UnigramSyncWire.failed();
        UnigramServerManagement.cache(slot, config);
        UnigramSyncJobService.update();
    }
    static String path(JSONObject config, String suffix) throws Exception {
        String profile = config.getString("profile_id");
        if (!UnigramSyncClient.validId(profile)) throw UnigramSyncWire.failed();
        return "/v1/profiles/" + profile + suffix;
    }
    private static UnigramSettingsSync.Selection selection() {
        UnigramSettingsSync.Selection value = UnigramSettingsTransfer.selection();
        return new UnigramSettingsSync.Selection(true, false, value.categories, value.fields);
    }
    private static String policy(UnigramSettingsSync.Selection selection) throws Exception {
        return UnigramSyncWire.hex(UnigramSyncCrypto.hash(UnigramSyncWire.utf8(selection.categories.toString() + "\n" + selection.fields.toString())));
    }
    static Result ok(String message) { return new Result(message, null, null); }
    static void work(Work action, Callback callback) {
        work(action, callback, true);
    }
    private static void work(Work action, Callback callback, boolean settingsWork) {
        if (!BUSY.compareAndSet(false, true)) { if (callback != null) callback.complete(ok("busy")); return; }
        WORKER.execute(() -> {
            Result result;
            try {
                result = action.run(); failures = 0;
                if (settingsWork) {
                    idleChecks = "up_to_date".equals(result.message) ? Math.min(idleChecks+1, 2) : 0;
                    long interval = streamReady ? 300000L : 30000L << idleChecks;
                    nextAttempt = android.os.SystemClock.elapsedRealtime() + (SYNC_REQUESTED.get() ? 2000 : interval + (long)(Math.random()*interval/10));
                }
            }
            catch (Exception failed) {
                ++failures;
                if (settingsWork) nextAttempt = android.os.SystemClock.elapsedRealtime() + Math.min(300000, 2000L << Math.min(failures, 7)) + (long)(Math.random()*2000);
                result = ok(failed instanceof UnigramSyncHttp.HttpFailure ? ((UnigramSyncHttp.HttpFailure)failed).code : "unavailable");
            }
            status = result.message; BUSY.set(false);
            wakeTimer(0);
            final Result delivered = result;
            if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.complete(delivered));
        });
    }
    public static String status() { return status; }
    public static void forget(int slot, Callback callback) {
        policyChanged();
        UnigramSettingsFile.Account captured = UnigramServerManagement.account(slot);
        Work action = () -> {
            if (captured == null || UserConfig.selectedAccount != slot || !UserConfig.getInstance(slot).isClientActivated() || !captured.matches(UnigramSettingsTransfer.account(slot))) return ok("paused");
            String id = "sync_" + UnigramSyncWire.accountScope(captured);
            if (!flags().edit().putBoolean(id, false).putBoolean(id + "_history", false).commit()) throw UnigramSyncWire.failed();
            UnigramSyncJobService.update();
            UnigramSecretStore.delete(ApplicationLoader.applicationContext, id);
            if (UnigramSecretStore.contains(ApplicationLoader.applicationContext, id)) throw UnigramSyncWire.failed();
            UnigramServerManagement.clearCache(captured);
            UnigramSyncCheckpoint.remove(captured);
            if (!flags().edit().remove(id).remove(id + "_history").commit()) throw UnigramSyncWire.failed();
            return ok("disconnected");
        };
        // Cancellation finishes on WORKER. Queue removal behind it so an in-flight
        // info request cannot reject Forget as busy or restore the old cache.
        WORKER.execute(() -> {
            Result result;
            try { result = action.run(); }
            catch (Exception unavailable) { result = ok("unavailable"); }
            status = result.message;
            Result delivered = result;
            if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.complete(delivered));
        });
    }
    static long policyGeneration() { return POLICY_GENERATION.get(); }
    public static void policyChanged() {
        POLICY_GENERATION.incrementAndGet();
        UnigramSyncHttp http = transport; if (http != null) http.cancel();
        stopWatching(); SYNC_REQUESTED.set(true); retryStream = 0;
        nextAttempt = 0;
        HISTORY_REQUESTED.set(true); nextHistoryAttempt = 0;
        wakeTimer(0);
    }
    public static boolean enabled(int slot) {
        try { return flags().getBoolean(secret(slot), false); } catch (Exception unavailable) { return false; }
    }
    public static boolean historyEnabled(int slot) {
        try { return historyAvailable(slot)
                && flags().getBoolean(secret(slot) + "_history", false) && UnigramChatSettings.bool("EnableSaveDeletedMessages"); }
        catch (Exception unavailable) { return false; }
    }
    public static boolean historyAvailable(int slot) {
        return UnigramCloudSyncSettings.backend(slot) == UnigramCloudSyncSettings.Backend.SERVER
                && !UnigramBotSync.enabled(slot) && !UnigramBotSync.receiveEnabled(slot);
    }
    static boolean automaticWork(int slot) { return enabled(slot) || historyEnabled(slot); }
    public static void historyChanged(int slot) {
        HISTORY_REQUESTED.set(true);
        nextHistoryAttempt = Math.min(nextHistoryAttempt, android.os.SystemClock.elapsedRealtime()+5000);
        wakeTimer(5000);
    }
    public static void openHistoryChat(int slot, long dialog, String peer) {
        UnigramHistorySync.Focus prior = UnigramHistorySync.focus;
        if (prior != null && prior.slot == slot && prior.dialog == dialog && prior.peer.equals(peer)) return;
        UnigramHistorySync.focus = new UnigramHistorySync.Focus(slot, dialog, peer);
        HISTORY_REQUESTED.set(true); nextHistoryAttempt = 0; wakeTimer(0);
    }
    public static void closeHistoryChat(int slot, long dialog) {
        UnigramHistorySync.Focus prior = UnigramHistorySync.focus;
        if (prior != null && prior.slot == slot && prior.dialog == dialog) UnigramHistorySync.focus = null;
    }
    public static void setHistoryEnabled(int slot, boolean enabled, Callback callback) {
        if (!enabled) {
            policyChanged();
            try { if (!flags().edit().putBoolean(secret(slot) + "_history", false).commit()) throw UnigramSyncWire.failed(); }
            catch (Exception unavailable) { status = "unavailable"; }
            UnigramSyncJobService.update();
            WORKER.execute(() -> {
                String message = "history_paused";
                try { JSONObject config = read(slot); if (config != null) { config.put("history_enabled", false); save(slot, config); } }
                catch (Exception unavailable) { message = "unavailable"; }
                String result = message;
                if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.complete(ok(result)));
            });
            return;
        }
        work(() -> {
            JSONObject config = read(slot);
            if (!historyAvailable(slot)) return ok("history_server_only");
            if (config == null || !config.optBoolean("connected")) return ok("not_connected");
            requireActive(slot, config);
            config.put("history_enabled", true); save(slot, config);
            SYNC_REQUESTED.set(true); nextAttempt = 0;
            return ok("history_enabled");
        }, callback);
    }
    public static void start() {
        if (started) return; started = true;
        UnigramSyncPairing.restoreCleanup();
        UnigramBotSync.start();
        Map<SharedPreferences, String> sources = new HashMap<>();
        sources.put(flagsFor("nx-general-v1"), "general");
        sources.put(flagsFor("nx-chats-v1"), "chats");
        sources.put(flagsFor("nx_nagram_translation"), "translator");
        sources.put(UnigramGhostSettings.preferences(), "ghost");
        SharedPreferences.OnSharedPreferenceChangeListener changes = (preferences, key) -> {
            recordPreference(sources.get(preferences), key);
            SYNC_REQUESTED.set(true);
            nextAttempt = Math.min(nextAttempt, android.os.SystemClock.elapsedRealtime()+2000);
            wakeTimer(2000);
        };
        for (SharedPreferences preferences : sources.keySet()) preferences.registerOnSharedPreferenceChangeListener(changes);
        listeners = changes;
        enabledListener = (preferences, key) -> wakeTimer(0);
        flags().registerOnSharedPreferenceChangeListener(enabledListener);
        accountListener = (id, account, args) -> policyChanged();
        NotificationCenter.getGlobalInstance().addObserver(accountListener, NotificationCenter.activeAccountChanged);
        UnigramSyncJobService.update();
        timer = () -> {
            timerDue = Long.MAX_VALUE;
            if (!TICK_PENDING.compareAndSet(false, true)) { TICK_REQUESTED.set(true); return; }
            WORKER.execute(() -> {
                try { checkAutomatic(); }
                finally {
                    TICK_PENDING.set(false);
                    if (TICK_REQUESTED.getAndSet(false)) wakeTimer(0);
                }
            });
        };
        wakeTimer(0);
    }
    private static void wakeTimer(long delay) {
        AndroidUtilities.runOnUIThread(() -> {
            if (timer == null || ApplicationLoader.mainInterfacePaused) return;
            long due = android.os.SystemClock.elapsedRealtime() + delay;
            if (timerDue <= due) return;
            timerDue = due;
            AndroidUtilities.cancelRunOnUIThread(timer);
            AndroidUtilities.runOnUIThread(timer, delay);
        });
    }
    private static void checkAutomatic() {
        if (ApplicationLoader.mainInterfacePaused) { stopWatching(); return; }
        int slot = UserConfig.selectedAccount;
        if (!UserConfig.getInstance(slot).isClientActivated() || !automaticWork(slot)) { stopWatching(); return; }
        startWatching(slot);
        if (BUSY.get()) return; // The active operation rearms the scheduler on completion.
        long now = android.os.SystemClock.elapsedRealtime();
        boolean settings = enabled(slot) && now >= nextAttempt;
        boolean history = historyEnabled(slot) && now >= nextHistoryAttempt;
        if (settings || history) {
            work(() -> {
                Result result = ok("up_to_date");
                if (history) nextHistoryAttempt = android.os.SystemClock.elapsedRealtime()+30000;
                if (settings) { SYNC_REQUESTED.set(false); result = settingsCycle(slot, false, false); }
                if (history) {
                    HISTORY_REQUESTED.set(false);
                    try {
                        historyCycle(slot);
                        nextHistoryAttempt = android.os.SystemClock.elapsedRealtime()+120000;
                    } catch (Exception failed) {
                        HISTORY_REQUESTED.set(true);
                        nextHistoryAttempt = android.os.SystemClock.elapsedRealtime()+30000;
                        throw failed;
                    }
                    if (HISTORY_REQUESTED.get()) nextHistoryAttempt = Math.min(nextHistoryAttempt, android.os.SystemClock.elapsedRealtime()+5000);
                }
                return result;
            }, null, settings);
        } else {
            long due = now + 30000; // Lightweight account/connection safety check, not an exchange.
            if (enabled(slot)) due = Math.min(due, nextAttempt);
            if (historyEnabled(slot)) due = Math.min(due, nextHistoryAttempt);
            if (!WATCHING.get()) due = Math.min(due, retryStream);
            wakeTimer(Math.max(1000, due-now));
        }
    }
    public static void foregroundChanged() {
        UnigramBotSync.foregroundChanged();
        SYNC_REQUESTED.set(true); retryStream = 0;
        nextAttempt = 0;
        HISTORY_REQUESTED.set(true); nextHistoryAttempt = 0;
        wakeTimer(0);
    }
    private static SharedPreferences flagsFor(String name) {
        return ApplicationLoader.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE);
    }
    private static void recordPreference(String source, String key) {
        if (source == null) return;
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; ++slot) {
                if (!UserConfig.getInstance(slot).isClientActivated()) continue;
                try {
                    if ("ghost".equals(source)) {
                        if (key == null || key.equals(UnigramGhostSettings.key(UnigramSettingsTransfer.account(slot)))) recordEdit(slot, "ghost.State");
                    } else {
                        UnigramSettingsSync.Field changed = UnigramSettingsSync.resolveBinding(source, key);
                        if (changed != null) recordEdit(slot, changed.id);
                        for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) {
                            boolean secret = field.secret && ("revision".equals(key) || ("migrated_" + field.key).equals(key));
                            if (source.equals(field.source) && (key == null || secret)) recordEdit(slot, field.id);
                        }
                    }
                } catch (Exception unavailable) { status = "unavailable"; }
            }
        }
    }
    private static void recordEdit(int slot, String id) throws Exception {
        if (applying || UnigramSettingsTransfer.isApplying()) return;
        JSONObject config = read(slot);
        if (config == null || !config.optBoolean("connected") || config.optBoolean("access_revoked")) return;
        UnigramSettingsSync.Field field = UnigramSettingsSync.find(id);
        UnigramSettingsSync.Selection selected = selection();
        if (field == null || !UnigramSyncClient.allows(field, PLATFORM, UnigramSettingsSync.Operation.SEND, selected)) return;
        UnigramSyncCheckpoint baseline = new UnigramSyncCheckpoint(config);
        UnigramSyncCheckpoint edits = UnigramSyncCheckpoint.localEdits(config);
        UnigramSettingsFile.Document snapshot = UnigramSettingsTransfer.syncSnapshot(slot);
        UnigramSyncClient.Entry prior = edits.state.entries.get(id);
        if (prior != null ? UnigramSyncClient.matchesLocalValue(snapshot, id, prior.value)
                : baseline.state.observed.containsKey(id) && UnigramSyncClient.matchesLocalValue(snapshot, id, baseline.state.observed.get(id))) return;
        edits.state.counter = Math.max(edits.state.counter, baseline.state.counter);
        if (edits.state.recordField(id, snapshot, selected, config.getString("device_id"))) edits.save();
    }
    static void imported(int slot, UnigramSettingsFile.Preview preview, Set<String> approved) {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            if (applying) return;
            for (UnigramSettingsFile.Change change : preview.changes) {
                if (approved.contains(change.id)) {
                    try { recordEdit(slot, change.id); }
                    catch (Exception unavailable) { status = "unavailable"; }
                }
            }
        }
        SYNC_REQUESTED.set(true); nextAttempt = 0;
        wakeTimer(0);
    }
    static boolean ghostChanged(int slot, UnigramSettingsFile.Account account) {
        return accountFieldChanged(slot, account, "ghost.State");
    }
    static boolean accountFieldChanged(int slot, UnigramSettingsFile.Account account, String id) {
        try {
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                if (!account.matches(UnigramSettingsTransfer.account(slot))) return false;
                recordEdit(slot, id);
            }
        } catch (Exception unavailable) { status = "unavailable"; return false; }
        SYNC_REQUESTED.set(true);
        nextAttempt = 0;
        AndroidUtilities.runOnUIThread(() -> {
            if (slot == UserConfig.selectedAccount && !ApplicationLoader.mainInterfacePaused && enabled(slot)) {
                synchronize(slot, false, false, null);
            }
        });
        return true;
    }
    public static void backgroundChanged() {
        stopWatching(); UnigramServerManagement.backgroundChanged(); UnigramBotSync.backgroundChanged();
        if (timer != null) AndroidUtilities.cancelRunOnUIThread(timer);
        timerDue = Long.MAX_VALUE;
    }
    private static void stopWatching() {
        streamReady = false;
        UnigramSyncHttp events = eventTransport; if (events != null) events.cancel();
    }
    private static void startWatching(int slot) {
        if (streamSlot != slot && WATCHING.get()) { stopWatching(); return; }
        if (!automaticWork(slot) || !UserConfig.getInstance(slot).isClientActivated()
                || android.os.SystemClock.elapsedRealtime() < retryStream || !WATCHING.compareAndSet(false, true)) return;
        streamSlot = slot;
        EVENTS.execute(() -> {
            try {
                JSONObject config = read(slot);
                if (config == null || (!config.optBoolean("enabled") && !historyEnabled(slot)) || ApplicationLoader.mainInterfacePaused) return;
                try (UnigramSyncHttp http = new UnigramSyncHttp(config)) {
                    eventTransport = http;
                    if (ApplicationLoader.mainInterfacePaused || !automaticWork(slot)) return;
                    http.watch(path(config, "/events"), () -> {
                        streamReady = true; streamFailures = 0;
                        SYNC_REQUESTED.set(true); nextAttempt = 0;
                        HISTORY_REQUESTED.set(true); nextHistoryAttempt = 0; wakeTimer(0);
                    }, () -> {
                        SYNC_REQUESTED.set(true); nextAttempt = 0;
                        HISTORY_REQUESTED.set(true); nextHistoryAttempt = 0; wakeTimer(0);
                    });
                }
            } catch (Exception unavailable) {
                if (unavailable instanceof UnigramSyncHttp.HttpFailure && (((UnigramSyncHttp.HttpFailure)unavailable).status == 401
                        || ((UnigramSyncHttp.HttpFailure)unavailable).status == 403 || ((UnigramSyncHttp.HttpFailure)unavailable).status == 410)) {
                    setEnabled(slot, false, null); setHistoryEnabled(slot, false, null);
                }
            } finally {
                streamReady = false; eventTransport = null;
                retryStream = android.os.SystemClock.elapsedRealtime() + Math.min(120000, 2000L << Math.min(++streamFailures, 6)) + (long)(Math.random()*2000);
                WATCHING.set(false);
                wakeTimer(Math.max(1000, retryStream-android.os.SystemClock.elapsedRealtime()));
            }
        });
    }
    private static SharedPreferences.OnSharedPreferenceChangeListener listeners;
    private static SharedPreferences.OnSharedPreferenceChangeListener enabledListener;
    private static NotificationCenter.NotificationCenterDelegate accountListener;
    public static void setEnabled(int slot, boolean enabled, Callback callback) {
        if (!enabled) {
            policyChanged();
            try {
                if (!flags().edit().putBoolean(secret(slot), false).commit()) throw UnigramSyncWire.failed();
                UnigramSyncJobService.update();
            } catch (Exception unavailable) { status = "unavailable"; }
            WORKER.execute(() -> {
                String message = "paused";
                try { JSONObject config = read(slot); if (config != null) { config.put("enabled", false); save(slot, config); } }
                catch (Exception unavailable) { message = "unavailable"; }
                final String delivered = message;
                if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.complete(ok(delivered)));
            });
            return;
        }
        final long generation = policyGeneration();
        work(() -> {
            requireCurrent(generation);
            JSONObject config = read(slot);
            if (config == null || !config.optBoolean("connected")) return ok("not_connected");
            UnigramSyncCheckpoint checkpoint = new UnigramSyncCheckpoint(config);
            if (checkpoint.metadata.optBoolean("review", true)
                    || !policy(selection()).equals(checkpoint.metadata.optString("policy"))
                    || !checkpoint.metadata.has("sent_hash")) {
                config.put("enabled", false);
                save(slot, config);
                stopWatching();
                Result initial = cycle(slot, true, true);
                if (!"synced".equals(initial.message) && !"up_to_date".equals(initial.message)) return initial;
                config = read(slot);
                if (config == null) return ok("not_connected");
            }
            requireCurrent(generation);
            requireActive(slot, config);
            config.put("enabled", enabled); save(slot, config); return ok(enabled ? "enabled" : "paused");
        }, callback);
    }
    static void pauseForServer(int slot, String pin, Callback callback) {
        WORKER.execute(() -> {
            String message = "different_server";
            try {
                JSONObject config = read(slot);
                if (pin != null && !pin.isEmpty() && config != null && pin.equals(config.optString("pin"))) {
                    policyChanged();
                    if (!flags().edit().putBoolean(secret(slot), false).commit()) throw UnigramSyncWire.failed();
                    UnigramSyncJobService.update();
                    config.put("enabled", false).put("history_enabled", false); save(slot, config); message = "paused";
                }
            } catch (Exception unavailable) { message = "unavailable"; }
            final String delivered = message;
            if (callback != null) AndroidUtilities.runOnUIThread(() -> callback.complete(ok(delivered)));
        });
    }
    static void recoveryBackup(int slot, UnigramSettingsFile.Account account, JSONObject remote, Callback callback) {
        final long generation = policyGeneration();
        work(() -> {
            if (generation != policyGeneration() || !account.matches(UnigramSettingsTransfer.account(slot))) throw UnigramSyncWire.failed();
            JSONObject backup = UnigramSyncRecovery.backup(read(slot), account, remote);
            return new Result(backup == null ? "recovery_missing" : "recovery_backup", backup == null ? null : backup.toString(), null);
        }, callback, false);
    }
    static void prepareRecovery(int slot, UnigramSettingsFile.Account account, JSONObject remote, String endpoint, Callback callback) {
        final long generation = policyGeneration();
        work(() -> {
            if (generation != policyGeneration() || !account.matches(UnigramSettingsTransfer.account(slot))) throw UnigramSyncWire.failed();
            UnigramSyncHttp.origin(endpoint);
            UnigramSyncRecovery.Enrollment enrollment = UnigramSyncRecovery.enroll(read(slot), account, remote);
            enrollment.config.put("endpoint", endpoint).put("pin", remote.getString("pin"));
            if (generation != policyGeneration()) throw UnigramSyncWire.failed();
            save(slot, enrollment.config);
            return new Result("recovery_prepared", enrollment.request.toString(), null);
        }, callback, false);
    }
    static void completeRecovery(int slot, UnigramSettingsFile.Account account, JSONObject credential, String pin, String endpoint, Callback callback) {
        final long generation = policyGeneration();
        work(() -> {
            if (!account.matches(UnigramSettingsTransfer.account(slot)) || generation != policyGeneration()) throw UnigramSyncWire.failed();
            JSONObject config = read(slot); checkCredential(config, credential);
            boolean alreadyConnected = config.optBoolean("connected");
            long previousEpoch = UnigramSyncWire.number(config, "mode_epoch"), epoch = previousEpoch, revision = 0;
            UnigramSyncHttp.origin(endpoint);
            config.put("pin", pin).put("endpoint", endpoint); save(slot, config);
            try (UnigramSyncHttp http = new UnigramSyncHttp(config, generation)) {
                transport = http;
                UnigramSyncHttp.Reply reply = http.request("GET", path(config, "/control"), null, null);
                revision = Long.parseLong(reply.etag.replace("\"", ""));
                UnigramSyncWire.verifyControl(config, reply.body, revision, true);
                epoch = UnigramSyncWire.number(reply.body, "mode_epoch");
            } finally { transport = null; }
            if (!account.matches(UnigramSettingsTransfer.account(slot)) || generation != policyGeneration()) throw UnigramSyncWire.failed();
            config.remove("recovery_control"); config.remove("access_revoked");
            if (alreadyConnected && epoch != previousEpoch) adoptModeEpoch(slot, config, epoch, revision, generation);
            else config.put("mode_epoch", Long.toString(epoch));
            config.put("connected", true);
            if (!alreadyConnected) config.put("enabled", false);
            save(slot, config);
            if (!alreadyConnected) {
                UnigramSyncCheckpoint checkpoint = new UnigramSyncCheckpoint(config, true); checkpoint.save();
            }
            return ok("connected");
        }, callback, false);
    }
    public static void connect(int slot, String code, Callback callback) {
        final long generation = policyGeneration();
        work(() -> {
            if (generation != policyGeneration()) throw new IOException("Sync operation cancelled");
            JSONObject input = UnigramSyncWire.code("nxsync1:", code);
            UnigramSyncHttp.origin(input.getString("endpoint"));
            JSONObject config = read(slot);
            if ("bootstrap".equals(input.getString("kind"))) {
                if (config != null && config.optBoolean("connected") && !config.optBoolean("access_revoked")) return ok("already_connected");
                if (config == null || !config.optString("ticket").equals(input.getString("ticket"))) {
                    JSONObject administration = config == null ? null : config.optJSONObject("administration");
                    config = UnigramSyncWire.keys(UnigramSettingsTransfer.account(slot));
                    config.put("endpoint", input.getString("endpoint")).put("pin", input.getString("pin"))
                            .put("generation", input.getString("generation")).put("ticket", input.getString("ticket"))
                            .put("profile_id", UnigramSyncWire.id()).put("bootstrap_operation", UnigramSyncWire.id()).put("owner_seed", UnigramSyncWire.b64(UnigramSyncCrypto.random(32)))
                            .put("root_key", UnigramSyncWire.b64(UnigramSyncCrypto.random(32))).put("key_epoch", "1").put("mode_epoch", "1");
                    byte[] seed = UnigramSyncWire.unb64(config.getString("owner_seed"));
                    try { config.put("owner_public_key", UnigramSyncWire.b64(UnigramSyncCrypto.publicKey(seed))); } finally { Arrays.fill(seed, (byte)0); }
                    if (administration != null) config.put("administration", administration);
                    save(slot, config);
                }
                try (UnigramSyncHttp http = new UnigramSyncHttp(config, generation)) {
                    transport = http;
                    JSONObject credential;
                    try { credential = http.request("POST", "/v1/bootstrap", UnigramSyncWire.bootstrap(config), null).body; }
                    catch (UnigramSyncHttp.HttpFailure failed) { if (failed.status == 401) return ok("invitation_expired"); throw failed; }
                    checkCredential(config, credential);
                } finally { transport = null; }
            } else if ("join".equals(input.getString("kind"))) {
                if (config == null || !config.getString("device_id").equals(input.getString("device_id"))) return ok("device_request_required");
                if (config.optBoolean("connected")) return ok("already_connected");
                config.put("endpoint", input.getString("endpoint")).put("pin", input.getString("pin"))
                        .put("profile_id", input.getString("profile_id")).put("generation", input.getString("generation"));
                if (!config.optString("join_ticket").equals(input.getString("ticket"))) {
                    config.put("join_ticket", input.getString("ticket")).put("join_operation", UnigramSyncWire.id()); save(slot, config);
                }
                byte[] signed = new UnigramSyncClient.Writer("NX-SYNC-JOIN\0v1\0").field(config.getString("profile_id")).field(config.getString("generation"))
                        .field(config.getString("device_id")).field(config.getString("join_operation")).field(input.getString("ticket")).field(config.getString("token")).finish();
                JSONObject claim = new JSONObject().put("profile_id", config.getString("profile_id")).put("generation", config.getString("generation"))
                        .put("device_id", config.getString("device_id")).put("operation_id", config.getString("join_operation")).put("ticket", input.getString("ticket"))
                        .put("token", config.getString("token")).put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "device_seed", signed)));
                try (UnigramSyncHttp http = new UnigramSyncHttp(config, generation)) {
                    transport = http;
                    JSONObject joined;
                    try { joined = http.request("POST", "/v1/join", claim, null).body; }
                    catch (UnigramSyncHttp.HttpFailure failure) {
                        if (failure.status == 401) return ok("invitation_expired");
                        throw failure;
                    }
                    checkCredential(config, joined.getJSONObject("credential"));
                    byte[] wrapping = UnigramSyncWire.unb64(input.getString("wrapping_key")), plaintext = null;
                    try {
                        plaintext = UnigramSyncCrypto.open(wrapping, 2, invitationAAD(config), UnigramSyncWire.unb64(joined.getString("box")));
                        JSONObject shared = new JSONObject(new String(plaintext, java.nio.charset.StandardCharsets.UTF_8));
                        if (!UnigramSyncWire.account(shared).matches(UnigramSettingsTransfer.account(slot))) throw UnigramSyncWire.failed();
                        config.put("root_key", shared.getString("root_key")).put("owner_public_key", shared.getString("owner_public_key"))
                                .put("key_epoch", shared.getString("key_epoch")).put("mode_epoch", shared.getString("mode_epoch"));
                        if (shared.has("owner_seed")) {
                            byte[] seed = UnigramSyncWire.unb64(shared.getString("owner_seed"));
                            try { if (!Arrays.equals(UnigramSyncCrypto.publicKey(seed), UnigramSyncWire.unb64(shared.getString("owner_public_key")))) throw UnigramSyncWire.failed(); }
                            finally { Arrays.fill(seed, (byte)0); }
                            config.put("owner_seed", shared.getString("owner_seed"));
                        }
                        if (shared.has("administration")) config.put("administration", shared.getJSONObject("administration"));
                        UnigramSyncHttp.Reply control = http.request("GET", path(config, "/control"), null, null);
                        UnigramSyncWire.verifyControl(config, control.body, Long.parseLong(control.etag.replace("\"", "")));
                    } finally { Arrays.fill(wrapping, (byte)0); if (plaintext != null) Arrays.fill(plaintext, (byte)0); }
                } finally { transport = null; }
            } else throw UnigramSyncWire.failed();
            if (generation != policyGeneration()) throw new IOException("Sync operation cancelled");
            config.remove("ticket"); config.remove("join_ticket"); config.remove("join_operation");
            config.put("connected", true); save(slot, config);
            UnigramSyncCheckpoint checkpoint = new UnigramSyncCheckpoint(config, true); checkpoint.save(); return ok("connected");
        }, callback);
    }
    private static void checkCredential(JSONObject config, JSONObject credential) throws Exception {
        for (String key : new String[]{"profile_id", "device_id", "generation", "token"}) {
            if (!config.getString(key).equals(credential.getString(key))) throw UnigramSyncWire.failed();
        }
    }
    public static void deviceOffer(int slot, Callback callback) {
        work(() -> {
            JSONObject config = read(slot);
            if (config == null || !config.optBoolean("connected") || config.optBoolean("access_revoked")) return ok("not_connected");
            if (!config.has("owner_seed")) return ok("owner_required");
            JSONObject offer = new JSONObject().put("version", 1);
            for (String key : new String[]{"endpoint", "profile_id", "generation"}) offer.put(key, config.getString(key));
            UnigramSyncWire.bind(offer, UnigramSettingsTransfer.account(slot));
            return new Result("device_offer", UnigramSyncWire.code("nxpair-offer1:", offer), null);
        }, callback);
    }
    public static void deviceRequest(int slot, Callback callback) {
        work(() -> {
            JSONObject config = read(slot);
            if (config != null && config.optBoolean("connected") && !config.optBoolean("access_revoked")) return ok("already_connected");
            if (config == null) { config = UnigramSyncWire.keys(UnigramSettingsTransfer.account(slot)); save(slot, config); }
            JSONObject request = new JSONObject().put("version", 1).put("device_id", config.getString("device_id")).put("public_key", config.getString("device_public_key"));
            UnigramSyncWire.bind(request, UnigramSettingsTransfer.account(slot));
            return new Result("device_request", UnigramSyncWire.code("nxdevice1:", request), null);
        }, callback);
    }
    private static byte[] invitationAAD(JSONObject config) throws Exception {
        return new UnigramSyncClient.Writer("NX-SYNC-KEYS\0v1\0").field(config.getString("profile_id")).field(config.getString("generation")).field(config.getString("device_id")).finish();
    }
    public static void addDevice(int slot, String requestCode, Callback callback) {
        work(() -> {
            JSONObject config = read(slot);
            if (config == null || !config.has("owner_seed")) return ok("owner_required");
            JSONObject device = UnigramSyncWire.code("nxdevice1:", requestCode);
            if (!UnigramSyncWire.account(device).matches(UnigramSettingsTransfer.account(slot)) || !UnigramSyncClient.validId(device.getString("device_id"))
                    || UnigramSyncWire.unb64(device.getString("public_key")).length != 32) throw UnigramSyncWire.failed();
            if (device.has("target_profile_id")) UnigramSyncPairingCode.verifyTarget(device, config);
            UnigramSyncCheckpoint checkpoint = new UnigramSyncCheckpoint(config);
            JSONObject pending = checkpoint.metadata.optJSONObject("enrollment");
            if (pending != null && pending.has("expires_at") && UnigramSyncWire.number(pending, "expires_at") <= System.currentTimeMillis()/1000+INVITATION_REFRESH_SECONDS) {
                checkpoint.metadata.remove("enrollment"); checkpoint.save(); pending = null;
            }
            try (UnigramSyncHttp http = new UnigramSyncHttp(config)) {
                transport = http;
                if (pending == null || !pending.getString("device_id").equals(device.getString("device_id"))) {
                    UnigramSyncHttp.Reply reply = http.request("GET", path(config, "/control"), null, null);
                    long revision = Long.parseLong(reply.etag.replace("\"", ""));
                    if (revision == Long.MAX_VALUE) throw UnigramSyncWire.failed();
                    JSONObject control = reply.body;
                    UnigramSyncWire.verifyControl(config, control, revision);
                    JSONArray members = control.getJSONArray("members");
                    boolean found = false;
                    for (int index = 0; index < members.length(); ++index) {
                        JSONObject member = members.getJSONObject(index);
                        if (member.getString("device_id").equals(device.getString("device_id"))) {
                            if (!member.getString("public_key").equals(device.getString("public_key"))) throw UnigramSyncWire.failed(); found = true;
                        }
                    }
                    if (!found) members.put(new JSONObject().put("device_id", device.getString("device_id")).put("public_key", device.getString("public_key")).put("role", "writer"));
                    control.put("operation_id", UnigramSyncWire.id()).put("expected_revision", Long.toString(revision));
                    control.put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "owner_seed", UnigramSyncWire.controlBytes(control))));
                    JSONObject share = new JSONObject(); UnigramSyncWire.bind(share, UnigramSettingsTransfer.account(slot));
                    for (String key : new String[]{"root_key", "owner_public_key", "owner_seed", "key_epoch", "mode_epoch"}) share.put(key, config.getString(key));
                    if (config.has("administration")) share.put("administration", config.getJSONObject("administration"));
                    String ticket = UnigramSyncWire.token(); byte[] wrapping = UnigramSyncCrypto.random(32);
                    JSONObject target = new JSONObject(config.toString()).put("device_id", device.getString("device_id"));
                    byte[] box, shared = UnigramSyncWire.utf8(share.toString());
                    String wrappingCode;
                    try { box = UnigramSyncCrypto.seal(wrapping, 2, invitationAAD(target), shared); wrappingCode = UnigramSyncWire.b64(wrapping); }
                    finally { Arrays.fill(wrapping, (byte)0); Arrays.fill(shared, (byte)0); }
                    JSONObject code = new JSONObject().put("version", 1).put("kind", "join").put("endpoint", config.getString("endpoint")).put("pin", config.getString("pin"))
                            .put("profile_id", config.getString("profile_id")).put("generation", config.getString("generation")).put("device_id", device.getString("device_id"))
                            .put("ticket", ticket).put("wrapping_key", wrappingCode);
                    JSONObject invitation = new JSONObject().put("profile_id", config.getString("profile_id")).put("generation", config.getString("generation"))
                            .put("operation_id", UnigramSyncWire.id()).put("expected_revision", Long.toString(revision+1)).put("device_id", device.getString("device_id"))
                            .put("ticket_hash", UnigramSyncWire.b64(UnigramSyncCrypto.hash(UnigramSyncWire.utf8(ticket)))).put("box", UnigramSyncWire.b64(box));
                    byte[] signed = new UnigramSyncClient.Writer("NX-SYNC-INVITE\0v1\0").field(invitation.getString("profile_id")).field(invitation.getString("generation"))
                            .field(invitation.getString("operation_id")).field(invitation.getString("device_id")).counter(revision+1)
                            .raw(UnigramSyncWire.unb64(invitation.getString("ticket_hash"))).raw(UnigramSyncCrypto.hash(box)).finish();
                    invitation.put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "owner_seed", signed)));
                    pending = new JSONObject().put("device_id", device.getString("device_id")).put("control", control).put("invitation", invitation).put("code", code);
                    checkpoint.metadata.put("enrollment", pending); checkpoint.save();
                }
                http.request("PUT", path(config, "/control"), pending.getJSONObject("control"), null);
                JSONObject issued = http.request("POST", path(config, "/invitations"), pending.getJSONObject("invitation"), null).body;
                if (UnigramSyncWire.number(issued, "expires_at") <= System.currentTimeMillis()/1000) {
                    checkpoint.metadata.remove("enrollment"); checkpoint.save(); return ok("invitation_expired");
                }
                pending.put("expires_at", issued.getString("expires_at")); checkpoint.save();
                JSONObject code = pending.getJSONObject("code").put("expires_at", issued.getString("expires_at"));
                return new Result("invitation", UnigramSyncWire.code("nxsync1:", code), null);
            } finally { transport = null; }
        }, callback);
    }
    public static void ping(int slot, Callback callback) {
        work(() -> {
            JSONObject config = read(slot); if (config == null || !config.has("endpoint")) return ok("not_connected");
            try (UnigramSyncHttp http = new UnigramSyncHttp(config)) {
                transport = http; long started = android.os.SystemClock.elapsedRealtime();
                JSONObject health = http.request("GET", "/health", null, null).body;
                if (health.getInt("protocol_version") != 1 || !"ready".equals(health.getString("status"))) return ok("not_ready");
                return ok("ping:" + (android.os.SystemClock.elapsedRealtime()-started));
            } finally { transport = null; }
        }, callback);
    }
    public static void synchronize(int slot, boolean review, boolean publishLocal, Callback callback) {
        work(() -> { SYNC_REQUESTED.set(false); return cycle(slot, review, publishLocal); }, callback);
    }
    public static void clearData(int slot, Callback callback) {
        final long generation = policyGeneration();
        work(() -> {
            requireCurrent(generation);
            JSONObject config = read(slot);
            if (config == null || !config.optBoolean("connected")) return ok("not_connected");
            requireActive(slot, config);
            if (!config.has("owner_seed")) return ok("clear_owner_required");
            config.put("enabled", false).put("history_enabled", false);
            save(slot, config);
            stopWatching();
            try (UnigramSyncHttp http = new UnigramSyncHttp(config, generation)) {
                transport = http;
                JSONObject control = config.optJSONObject("pending_clear");
                if (control == null) {
                    if (config.has("pending_clear")) throw UnigramSyncWire.failed();
                    UnigramSyncHttp.Reply reply = http.request("GET", path(config, "/control"), null, null);
                    control = reply.body;
                    long expected = UnigramSyncWire.number(control, "expected_revision");
                    if (expected >= Long.MAX_VALUE - 1) throw UnigramSyncWire.failed();
                    long revision = expected + 1;
                    UnigramSyncWire.verifyControl(config, control, revision, true);
                    if (!reply.etag.equals("\"" + revision + "\"")) throw UnigramSyncWire.failed();
                    long epoch = UnigramSyncWire.number(control, "mode_epoch");
                    if (epoch == Long.MAX_VALUE) throw UnigramSyncWire.failed();
                    control.put("expected_revision", Long.toString(revision)).put("mode_epoch", Long.toString(epoch + 1))
                            .put("operation_id", UnigramSyncWire.id());
                    control.remove("new_owner_signature");
                    control.put("signature", UnigramSyncWire.b64(UnigramSyncWire.sign(config, "owner_seed", UnigramSyncWire.controlBytes(control))));
                    requireCurrent(generation);
                    config.put("pending_clear", control);
                    save(slot, config);
                }
                long expected = UnigramSyncWire.number(control, "expected_revision");
                if (expected == Long.MAX_VALUE) throw UnigramSyncWire.failed();
                UnigramSyncWire.verifyControl(config, control, expected + 1, true);
                UnigramSyncHttp.Reply reply = http.request("PUT", path(config, "/control"), control, null);
                if (!control.getString("operation_id").equals(reply.body.getString("operation_id"))
                        || UnigramSyncWire.number(reply.body, "revision") != expected + 1) throw UnigramSyncWire.failed();
                adoptModeEpoch(slot, config, UnigramSyncWire.number(control, "mode_epoch"), expected + 1, generation);
                return ok("cloud_cleared");
            } finally { transport = null; }
        }, callback);
    }
    static void adoptModeEpoch(int slot, JSONObject config, long epoch, long revision, long generation) throws Exception {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            requireCurrent(generation);
            requireActive(slot, config);
            config.put("mode_epoch", Long.toString(epoch)).put("enabled", false).put("history_enabled", false);
            config.remove("pending_clear");
            UnigramSyncCheckpoint checkpoint = new UnigramSyncCheckpoint(config, true);
            checkpoint.metadata.put("control_revision", Long.toString(revision));
            checkpoint.save();
            save(slot, config);
            stopWatching();
        }
    }
    private static Result cycle(int slot, boolean review, boolean publishLocal) throws Exception {
        Result result = settingsCycle(slot, review, publishLocal);
        if ((review && !publishLocal) || !historyEnabled(slot)) return result;
        historyCycle(slot);
        return ok("paused".equals(result.message) ? "synced" : result.message);
    }
    private static void historyCycle(int slot) throws Exception {
        long generation = policyGeneration();
        JSONObject config = read(slot);
        if (config == null || !config.optBoolean("connected")) return;
        requireActive(slot, config);
        try (UnigramSyncHttp http = new UnigramSyncHttp(config, generation)) {
            transport = http;
            UnigramHistorySync.exchange(slot, config, new UnigramSyncCheckpoint(config), http, generation);
        } catch (UnigramSyncHttp.HttpFailure failure) {
            if ("account_revoked".equals(failure.code)) config.put("access_revoked", true);
            if (failure.status == 401 || failure.status == 403 || failure.status == 410 || "server_reset".equals(failure.code) || "stale_epoch".equals(failure.code)) {
                config.put("enabled", false).put("history_enabled", false); save(slot, config);
            }
            throw failure;
        } catch (UnigramSyncWire.InvalidData invalid) {
            config.put("enabled", false).put("history_enabled", false); save(slot, config); throw invalid;
        } finally { transport = null; }
    }
    private static Result settingsCycle(int slot, boolean review, boolean publishLocal) throws Exception {
        long generation = policyGeneration();
        JSONObject config = read(slot); if (config == null || !config.optBoolean("connected")) return ok("not_connected");
        if (!review && !config.optBoolean("enabled")) return ok("paused");
        UnigramSyncCheckpoint checkpoint = new UnigramSyncCheckpoint(config);
        requireActive(slot, config);
        UnigramSettingsSync.Selection selected = selection();
        String fingerprint = policy(selected);
        if (!fingerprint.equals(checkpoint.metadata.optString("policy")) || checkpoint.metadata.has("applying")) checkpoint.metadata.put("review", true);
        if (checkpoint.metadata.optBoolean("review", true) && !review) { checkpoint.save(); return ok("review_required"); }
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            requireCurrent(generation);
            UnigramSettingsFile.Document local = UnigramSettingsTransfer.syncSnapshot(slot);
            checkpoint.replayLocalEdits(local);
            checkpoint.state.observe(local, selected, config.getString("device_id"), false, true);
            checkpoint.save();
        }
        try (UnigramSyncHttp http = new UnigramSyncHttp(config, generation)) {
            transport = http;
            UnigramSyncHttp.Reply stateReply = http.request("GET", path(config, "/state"), null, checkpoint.metadata.optString("etag"));
            if (stateReply.status != 304) {
                JSONObject remote = stateReply.body;
                long controlRevision = UnigramSyncWire.number(remote, "control_revision");
                if (controlRevision < UnigramSyncWire.number(checkpoint.metadata, "control_revision")) throw UnigramSyncWire.failed();
                UnigramSyncHttp.Reply controlReply = http.request("GET", path(config, "/control"), null, null);
                if (!controlReply.etag.equals("\""+controlRevision+"\"")) throw new IOException("retry");
                Map<String, byte[]> writers = UnigramSyncWire.verifyControl(config, controlReply.body, controlRevision, true);
                long epoch = UnigramSyncWire.number(controlReply.body, "mode_epoch");
                if (epoch != UnigramSyncWire.number(config, "mode_epoch")) {
                    adoptModeEpoch(slot, config, epoch, controlRevision, generation);
                    return ok("cloud_cleared");
                }
                JSONObject cursors = checkpoint.metadata.getJSONObject("cursors");
                JSONArray heads = remote.getJSONArray("heads");
                for (int index = 0; index < heads.length(); ++index) {
                    JSONObject head = heads.getJSONObject(index);
                    String device = head.getString("device_id");
                    if (!writers.containsKey(device)) throw UnigramSyncWire.failed();
                    JSONObject prior = cursors.optJSONObject(device);
                    if (prior != null) {
                        long before = UnigramSyncWire.number(prior, "sequence"), after = UnigramSyncWire.number(head, "sequence");
                        if (after < before || (after == before && !prior.getString("sha256").equals(head.getString("sha256")))) throw UnigramSyncWire.failed();
                        if (after == before) continue;
                    }
                    UnigramSyncHttp.Reply envelope = http.request("GET", path(config, "/envelopes/" + device), null, null);
                    if (!envelope.etag.equals("\"" + head.getString("revision") + "\"")) throw new IOException("retry");
                    checkpoint.state.merge(UnigramSyncWire.open(config, envelope.body, head, writers));
                    if (device.equals(config.getString("device_id"))) {
                        JSONObject pending = checkpoint.metadata.optJSONObject("pending");
                        if (pending != null && pending.getString("sequence").equals(head.getString("sequence"))
                                && pending.getString("payload").equals(envelope.body.getString("payload"))) {
                            checkpoint.metadata.put("sent_hash", checkpoint.metadata.getString("pending_hash")).remove("pending");
                        } else if (UnigramSyncWire.number(head, "sequence") > UnigramSyncWire.number(checkpoint.metadata, "sequence")) {
                            JSONObject abandoned = checkpoint.metadata.optJSONObject("abandoned");
                            if (abandoned == null || !abandoned.getString("payload").equals(envelope.body.getString("payload"))) throw UnigramSyncWire.failed();
                            checkpoint.metadata.remove("pending"); checkpoint.metadata.remove("abandoned");
                        }
                        checkpoint.metadata.put("revision", head.getString("revision")).put("sequence", head.getString("sequence"));
                    }
                    cursors.put(device, head);
                }
                checkpoint.metadata.put("control_revision", Long.toString(controlRevision)).put("etag", stateReply.etag);
                checkpoint.save();
            }
            if (publishLocal) {
                synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                    requireCurrent(generation); requireActive(slot, config);
                    abandonIfPolicyChanged(checkpoint, selection());
                    UnigramSettingsFile.Document local = UnigramSettingsTransfer.syncSnapshot(slot);
                    checkpoint.replayLocalEdits(local);
                    checkpoint.state.observe(local, selection(), config.getString("device_id"), true);
                    checkpoint.metadata.put("review", false).put("policy", policy(selection())).remove("applying"); checkpoint.save();
                }
            } else {
                UnigramSettingsFile.Preview preview;
                synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                    requireCurrent(generation);
                    requireActive(slot, config);
                    selected = selection();
                    UnigramSettingsFile.Document local = UnigramSettingsTransfer.syncSnapshot(slot);
                    checkpoint.replayLocalEdits(local);
                    checkpoint.state.observe(local, selected, config.getString("device_id"), false, true);
                    checkpoint.save();
                    preview = UnigramSettingsTransfer.syncPreview(slot, checkpoint.state.received(UnigramSettingsTransfer.account(slot), PLATFORM, selected), checkpoint.state.deleted(PLATFORM, selected));
                    if (review) return new Result("preview", null, preview);
                    Set<String> approved = applicable(preview);
                    if (!approved.isEmpty()) {
                        checkpoint.metadata.put("applying", true); checkpoint.save();
                        applying = true;
                        try { UnigramSettingsTransfer.apply(slot, preview, approved); }
                        finally { applying = false; }
                        checkpoint.state.observed.clear(); checkpoint.state.observe(UnigramSettingsTransfer.syncSnapshot(slot), selected, config.getString("device_id"), false, true);
                        checkpoint.metadata.remove("applying"); checkpoint.save();
                    }
                }
            }
            JSONObject upload = null;
            String outgoingHash = null;
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                requireCurrent(generation); requireActive(slot, config);
                selected = selection();
                if (!policy(selected).equals(checkpoint.metadata.getString("policy"))) return ok("review_required");
                byte[] payload = UnigramSyncClient.encode(UnigramSettingsTransfer.account(slot), PLATFORM, checkpoint.state.outgoing(config.getString("device_id"), PLATFORM, selected));
                try {
                    String digest = UnigramSyncWire.hex(UnigramSyncCrypto.hash(payload));
                    outgoingHash = digest;
                    JSONObject pending = checkpoint.metadata.optJSONObject("pending");
                    if (!digest.equals(checkpoint.metadata.optString("sent_hash"))) {
                        if (pending == null) {
                            long sequence = UnigramSyncWire.number(checkpoint.metadata, "sequence");
                            if (sequence == Long.MAX_VALUE) throw UnigramSyncWire.failed();
                            pending = UnigramSyncWire.envelope(config, payload, UnigramSyncWire.number(checkpoint.metadata, "revision"), sequence+1);
                            checkpoint.metadata.put("pending", pending).put("pending_hash", digest); checkpoint.save();
                        }
                        upload = pending;
                    }
                } finally { Arrays.fill(payload, (byte)0); }
            }
            if (upload != null) {
                requireCurrent(generation);
                requireActive(slot, config);
                JSONObject receipt = http.request("PUT", path(config, "/envelopes/" + config.getString("device_id")), upload, null).body;
                if (!upload.getString("operation_id").equals(receipt.getString("operation_id")) || UnigramSyncWire.number(receipt, "revision") != UnigramSyncWire.number(upload, "expected_revision")+1) throw UnigramSyncWire.failed();
                checkpoint.metadata.put("revision", receipt.getString("revision")).put("sequence", upload.getString("sequence"))
                        .put("sent_hash", checkpoint.metadata.getString("pending_hash")).remove("pending"); checkpoint.save();
                if (!outgoingHash.equals(checkpoint.metadata.getString("sent_hash"))) {
                    SYNC_REQUESTED.set(true); nextAttempt = 0;
                }
            }
            return ok(stateReply.status == 304 && upload == null ? "up_to_date" : "synced");
        } catch (UnigramSyncHttp.HttpFailure failed) {
            if ("account_revoked".equals(failed.code)) config.put("access_revoked", true);
            if (failed.status == 401 || failed.status == 403 || "server_reset".equals(failed.code)
                    || "profile_deleted".equals(failed.code) || "stale_epoch".equals(failed.code) || "not_found".equals(failed.code)) {
                config.put("enabled", false).put("history_enabled", false); save(slot, config);
            }
            throw failed;
        } catch (UnigramSyncWire.InvalidData invalid) {
            if (UserConfig.getInstance(slot).isClientActivated() && UnigramSyncWire.account(config).matches(UnigramSettingsTransfer.account(slot))) {
                config.put("enabled", false).put("history_enabled", false); save(slot, config); stopWatching();
            }
            throw invalid;
        } finally { transport = null; }
    }
    static void requireActive(int slot, JSONObject config) throws Exception {
        if (UserConfig.selectedAccount != slot || !UserConfig.getInstance(slot).isClientActivated()
                || !UnigramSyncWire.account(config).matches(UnigramSettingsTransfer.account(slot))) throw UnigramSyncWire.failed();
    }
    private static void requireCurrent(long generation) throws IOException {
        if (generation != policyGeneration()) throw new IOException("Sync selection changed");
    }
    private static void abandonIfPolicyChanged(UnigramSyncCheckpoint checkpoint, UnigramSettingsSync.Selection selected) throws Exception {
        if (!policy(selected).equals(checkpoint.metadata.optString("policy")) && checkpoint.metadata.has("pending")) {
            checkpoint.metadata.put("abandoned", checkpoint.metadata.getJSONObject("pending")).remove("pending");
        }
    }
    private static Set<String> applicable(UnigramSettingsFile.Preview preview) {
        Set<String> result = new HashSet<>();
        for (UnigramSettingsFile.Change change : preview.changes) if (change.group != UnigramSettingsFile.Group.NETWORK && change.group != UnigramSettingsFile.Group.RESOURCES) result.add(change.id);
        return result;
    }
    public static void apply(int slot, UnigramSettingsFile.Preview preview, Set<String> approved, Callback callback) {
        Set<String> chosen = new HashSet<>(approved);
        work(() -> {
            JSONObject config = read(slot); if (config == null) return ok("not_connected");
            UnigramSyncCheckpoint checkpoint = new UnigramSyncCheckpoint(config);
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                requireActive(slot, config);
                abandonIfPolicyChanged(checkpoint, selection());
                checkpoint.metadata.put("applying", true); checkpoint.save();
                applying = true;
                try { UnigramSettingsTransfer.apply(slot, preview, chosen); }
                finally { applying = false; }
                for (UnigramSettingsFile.Change change : preview.changes) {
                    if (!chosen.contains(change.id) && change.group != UnigramSettingsFile.Group.NETWORK && change.group != UnigramSettingsFile.Group.RESOURCES) UnigramSettingsTransfer.select(change.id, false, UnigramSettingsSync.Direction.OFF);
                }
                checkpoint.state.observed.clear(); checkpoint.state.observe(UnigramSettingsTransfer.syncSnapshot(slot), selection(), config.getString("device_id"), false, true);
                checkpoint.metadata.remove("applying"); checkpoint.metadata.put("review", false).put("policy", policy(selection())); checkpoint.save();
            }
            return ok("applied");
        }, callback);
    }
    private UnigramServerSync() { }
}
