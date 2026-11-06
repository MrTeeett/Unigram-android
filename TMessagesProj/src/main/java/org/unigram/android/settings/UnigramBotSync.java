package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.unigram.android.security.UnigramSecretStore;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_bots;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class UnigramBotSync {
    private static final long BOT_ID = 1433866570L;
    private static final String BOT_NAME = "NextAloneBot", HEAD_KEY = "nx_settings_v3";
    private static final String[] HEAD_KEYS = {HEAD_KEY, "nx_settings_v2", "nx_settings_v1"};
    private static final int CHUNK_SIZE = 3000, MAX_CHUNKS = 100, MAX_BYTES = 225000, BATCH_SIZE = 50;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean CRYPTO_BUSY = new AtomicBoolean();
    private static final Map<Integer, String> scopes = new HashMap<>();
    private static final Map<String, String> fingerprints = new HashMap<>();
    private static final Set<String> dirty = new HashSet<>();
    private static final Runnable automatic = UnigramBotSync::automatic;
    private static final Runnable polling = () -> checkAutomatic(UserConfig.selectedAccount, false, null);
    private static final Set<Runnable> statusListeners = new HashSet<>();
    private static final Set<String> reviews = new HashSet<>();
    private static Operation active;
    private static boolean started;
    private static SharedPreferences.OnSharedPreferenceChangeListener listener;
    private static NotificationCenter.NotificationCenterDelegate logoutListener;
    private static String lastStatus = "ready";

    public interface Callback { void complete(Result result); }
    public interface Progress { void update(String stage, int current, int total); }
    private interface JsonCallback { void complete(String data) throws Exception; }
    private interface Reply { void complete(TLObject response) throws Exception; }

    public static final class Result {
        public final String message;
        public final UnigramSettingsFile.Document document;
        public Runnable prepareApply, applied, reviewClosed;
        Result(String message, UnigramSettingsFile.Document document) { this.message = message; this.document = document; }
    }

    private UnigramBotSync() { }

    private static SharedPreferences flags() {
        return ApplicationLoader.applicationContext.getSharedPreferences("nx-bot-sync-v1", Context.MODE_PRIVATE);
    }

    private static String scope(int slot) throws Exception {
        String value = UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(slot));
        scopes.put(slot, value);
        return value;
    }

    public static boolean configured(int slot) {
        try { return UnigramSecretStore.contains(ApplicationLoader.applicationContext, "bot_sync_" + scope(slot)); }
        catch (Exception unavailable) { return false; }
    }

    public static boolean enabled(int slot) {
        try { return flags().getBoolean(scope(slot), false); }
        catch (Exception unavailable) { return false; }
    }

    public static String status() { return lastStatus; }
    public static String status(int slot) {
        try { return flags().getString("result_" + scope(slot), lastStatus); }
        catch (Exception unavailable) { return "secure_store_failed"; }
    }
    public static void addStatusListener(Runnable listener) { statusListeners.add(listener); }
    public static void removeStatusListener(Runnable listener) { statusListeners.remove(listener); }
    public static boolean receiveEnabled(int slot) {
        try { return flags().getBoolean("receive_" + scope(slot), false); }
        catch (Exception unavailable) { return false; }
    }
    static boolean automaticEnabled(int slot) { return enabled(slot) || receiveEnabled(slot); }
    public static int intervalMinutes(int slot) {
        try { return Math.max(15, Math.min(1440, flags().getInt("interval_" + scope(slot), 30))); }
        catch (Exception unavailable) { return 30; }
    }
    public static long lastCheck(int slot) {
        try { return flags().getLong("checked_" + scope(slot), 0); }
        catch (Exception unavailable) { return 0; }
    }
    public static long nextCheck(int slot) {
        try {
            String value = scope(slot);
            long checked = flags().getLong("checked_" + value, 0);
            return Math.max(checked == 0 ? 0 : checked + intervalMinutes(slot) * 60000L,
                    flags().getLong("retry_" + value, 0));
        } catch (Exception unavailable) { return Long.MAX_VALUE; }
    }
    public static boolean setInterval(int slot, int minutes) {
        if (minutes < 15 || minutes > 1440) return false;
        try {
            if (!flags().edit().putInt("interval_" + scope(slot), minutes).commit()) return false;
            UnigramSyncJobService.update(); schedulePolling(false); notifyStatus(); return true;
        } catch (Exception unavailable) { return false; }
    }
    public static Operation setReceiveEnabled(int slot, boolean enabled, Progress progress, Callback callback) {
        if (enabled) return begin(slot, "enable_receive", null, progress, callback);
        try {
            if (!flags().edit().putBoolean("receive_" + scope(slot), false).putString("result_" + scope(slot), "receive_off").commit()) throw UnigramSyncWire.failed();
            if (active != null && active.automaticUpload && active.slot == slot) active.cancel();
            UnigramSyncJobService.update(); schedulePolling(false);
            lastStatus = "receive_off"; notifyStatus(); callback.complete(new Result(lastStatus, null));
        } catch (Exception unavailable) { callback.complete(new Result("secure_store_failed", null)); }
        return null;
    }
    static void backgroundScheduleChanged() { notifyStatus(); }
    private static void notifyStatus() { for (Runnable listener : new HashSet<>(statusListeners)) listener.run(); }
    private static void baseline(String value, String head, String fingerprint, String sent) throws Exception {
        if (!flags().edit().putString("head_" + value, head).putString("fingerprint_" + value, fingerprint).putString("sent_" + value, sent)
                .remove("blocked_head_" + value).remove("blocked_fingerprint_" + value).remove("blocked_result_" + value).commit()) throw UnigramSyncWire.failed();
        fingerprints.put(value, fingerprint);
    }
    private static void schedulePolling(boolean opening) {
        AndroidUtilities.cancelRunOnUIThread(polling);
        int slot = UserConfig.selectedAccount;
        if (ApplicationLoader.mainInterfacePaused || !automaticEnabled(slot)) return;
        try { if (reviews.contains(scope(slot))) return; } catch (Exception unavailable) { return; }
        long now = System.currentTimeMillis(), next = nextCheck(slot);
        if (opening) {
            try { next = Math.max(lastCheck(slot) + 60000L, flags().getLong("retry_" + scope(slot), 0)); }
            catch (Exception unavailable) { return; }
        }
        AndroidUtilities.runOnUIThread(polling, Math.max(1000L, next - now));
    }
    static Operation checkAutomatic(int slot, boolean background, Callback callback) {
        if (!automaticEnabled(slot) || (background && System.currentTimeMillis() < nextCheck(slot))) {
            if (callback != null) callback.complete(new Result("not_due", null));
            schedulePolling(false); return null;
        }
        try { if (reviews.contains(scope(slot))) { if (callback != null) callback.complete(new Result("busy", null)); return null; } }
        catch (Exception unavailable) { if (callback != null) callback.complete(new Result("secure_store_failed", null)); return null; }
        if (active != null || CRYPTO_BUSY.get() || (!background && ApplicationLoader.mainInterfacePaused)) {
            if (callback != null) callback.complete(new Result("busy", null));
            if (!background) AndroidUtilities.runOnUIThread(polling, 60000L);
            return null;
        }
        return begin(slot, background ? "check_background" : "check", null, null, callback);
    }

    public static Operation configure(int slot, char[] password, Progress progress, Callback callback) {
        return begin(slot, "configure", password, progress, callback);
    }

    public static Operation send(int slot, Progress progress, Callback callback) {
        return begin(slot, "send", null, progress, callback);
    }

    public static Operation receive(int slot, Progress progress, Callback callback) {
        return begin(slot, "receive", null, progress, callback);
    }

    public static Operation delete(int slot, Progress progress, Callback callback) {
        try { String value = scope(slot); if (!flags().edit().putBoolean(value, false).putBoolean("receive_" + value, false).commit()) throw UnigramSyncWire.failed(); }
        catch (Exception unavailable) { callback.complete(new Result("secure_store_failed", null)); return null; }
        AndroidUtilities.cancelRunOnUIThread(automatic);
        AndroidUtilities.cancelRunOnUIThread(polling);
        if (active != null && active.automaticUpload && active.slot == slot) active.cancel();
        UnigramSyncJobService.update();
        return begin(slot, "delete", null, progress, callback);
    }

    public static Operation setEnabled(int slot, boolean enabled, Progress progress, Callback callback) {
        if (enabled) return begin(slot, "enable", null, progress, callback);
        try {
            if (!flags().edit().putBoolean(scope(slot), false).putString("result_" + scope(slot), "automatic_off").commit()) throw UnigramSyncWire.failed();
            if (active != null && active.automaticUpload && active.slot == slot) active.cancel();
            UnigramSyncJobService.update(); schedulePolling(false);
            lastStatus = "automatic_off"; notifyStatus(); callback.complete(new Result(lastStatus, null));
        } catch (Exception unavailable) { callback.complete(new Result("secure_store_failed", null)); }
        return null;
    }

    public static void forget(int slot, Callback callback) {
        try {
            String value = scope(slot);
            if (active != null && active.slot == slot) active.cancel();
            if (!flags().edit().remove(value).remove("receive_" + value).remove("head_" + value).remove("fingerprint_" + value).remove("sent_" + value)
                    .remove("blocked_head_" + value).remove("blocked_fingerprint_" + value).remove("blocked_result_" + value)
                    .remove("retry_" + value).remove("failures_" + value).remove("checked_" + value)
                    .putString("result_" + value, "forgotten").commit()) throw UnigramSyncWire.failed();
            dirty.remove(value); reviews.remove(value);
            fingerprints.remove(value);
            UnigramSecretStore.delete(ApplicationLoader.applicationContext, "bot_sync_" + value);
            UnigramSyncJobService.update(); schedulePolling(false);
            lastStatus = "forgotten"; notifyStatus(); callback.complete(new Result(lastStatus, null));
        } catch (Exception unavailable) { callback.complete(new Result("secure_store_failed", null)); }
    }

    public static void start() {
        if (started) return;
        started = true;
        listener = (preferences, key) -> AndroidUtilities.runOnUIThread(UnigramBotSync::changed);
        for (String name : new String[]{"nx-general-v1", "nx-chats-v1", "nx_nagram_translation", UnigramGhostSettings.PREFERENCES, UnigramPremiumSettings.PREFERENCES}) {
            ApplicationLoader.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener);
        }
        logoutListener = (id, account, args) -> {
            if (id != NotificationCenter.appDidLogout) return;
            if (active != null && active.slot == account) active.cancel();
            String value = scopes.remove(account);
            reviews.remove(value);
            if (value == null) return;
            dirty.remove(value); reviews.remove(value);
            fingerprints.remove(value);
            flags().edit().remove(value).remove("receive_" + value).remove("head_" + value).remove("fingerprint_" + value).remove("sent_" + value)
                    .remove("blocked_head_" + value).remove("blocked_fingerprint_" + value).remove("blocked_result_" + value)
                    .remove("retry_" + value).remove("failures_" + value).remove("checked_" + value).remove("result_" + value).commit();
            UnigramSyncJobService.update(); schedulePolling(false);
            try { UnigramSecretStore.delete(ApplicationLoader.applicationContext, "bot_sync_" + value); }
            catch (UnigramSecretStore.StoreException unavailable) { }
        };
        for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; ++slot) {
            try {
                if (UserConfig.getInstance(slot).isClientActivated()) {
                    String value = scope(slot);
                    String saved = flags().getString("fingerprint_" + value, "");
                    if (!saved.isEmpty()) fingerprints.put(value, saved);
                }
            }
            catch (Exception unavailable) { }
            NotificationCenter.getInstance(slot).addObserver(logoutListener, NotificationCenter.appDidLogout);
        }
        UnigramSyncJobService.update(); schedulePolling(false);
    }

    private static void changed() {
        int slot = UserConfig.selectedAccount;
        if (!enabled(slot)) return;
        try { dirty.add(scope(slot)); } catch (Exception unavailable) { return; }
        schedule();
    }

    private static void schedule() {
        AndroidUtilities.cancelRunOnUIThread(automatic);
        if (!ApplicationLoader.mainInterfacePaused) AndroidUtilities.runOnUIThread(automatic, 5000);
    }

    private static void automatic() {
        int slot = UserConfig.selectedAccount;
        if (active != null || ApplicationLoader.mainInterfacePaused || !enabled(slot)) return;
        try {
            String value = scope(slot);
            if (reviews.contains(value) || System.currentTimeMillis() < flags().getLong("retry_" + value, 0) || !dirty.remove(value)) return;
            if (fingerprint(UnigramSettingsTransfer.snapshot(slot)).equals(flags().getString("sent_" + value, ""))) { lastStatus = "up_to_date"; return; }
        } catch (Exception unavailable) { return; }
        Operation operation = begin(slot, "automatic", null, null, result -> {
            if (!"saved".equals(result.message)) {
                try { dirty.add(scope(slot)); } catch (Exception unavailable) { }
            }
        });
        if (operation != null) operation.automaticUpload = true;
    }

    public static void foregroundChanged() {
        try {
            int slot = UserConfig.selectedAccount;
            String value = scope(slot);
            if (active != null && active.slot != slot) active.cancel();
        } catch (Exception unavailable) { }
        schedule(); schedulePolling(true); UnigramSyncJobService.update();
    }
    public static void backgroundChanged() {
        AndroidUtilities.cancelRunOnUIThread(automatic);
        AndroidUtilities.cancelRunOnUIThread(polling);
        if (active != null && active.automaticUpload && !active.background) active.cancel();
    }
    public static void policyChanged() {
        AndroidUtilities.runOnUIThread(() -> {
            if (active != null) active.cancel();
            changed(); schedulePolling(true); UnigramSyncJobService.update();
        });
    }

    private static Operation begin(int slot, String action, char[] password, Progress progress, Callback callback) {
        start();
        try {
            if (reviews.contains(scope(slot)) && !"delete".equals(action)) {
                if (password != null) Arrays.fill(password, '\0');
                if (callback != null) callback.complete(new Result("busy", null));
                return null;
            }
        } catch (Exception unavailable) {
            if (password != null) Arrays.fill(password, '\0');
            if (callback != null) callback.complete(new Result("secure_store_failed", null));
            return null;
        }
        if (active != null || CRYPTO_BUSY.get()) {
            if (password != null) Arrays.fill(password, '\0');
            if (callback != null) callback.complete(new Result("busy", null));
            return null;
        }
        Operation operation = new Operation(slot, action, password, progress, callback);
        active = operation;
        AndroidUtilities.runOnUIThread(operation::start);
        return operation;
    }

    private static String fingerprint(UnigramSettingsFile.Document document) throws Exception {
        byte[] value = UnigramSettingsFile.encode(document);
        try { return UnigramSyncWire.hex(MessageDigest.getInstance("SHA-256").digest(value)); }
        finally { Arrays.fill(value, (byte) 0); }
    }

    private static final class ReviewBaseline {
        final int slot;
        final String local, sent, knownLocal, knownSent;
        final UnigramSettingsSync.Selection selection;
        String pendingLocal, pendingSent;
        boolean prepared;

        ReviewBaseline(int slot, String scope) throws Exception {
            this.slot = slot;
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                selection = UnigramSettingsTransfer.selection();
                local = fingerprint(UnigramSettingsTransfer.syncSnapshot(slot));
                sent = fingerprint(UnigramSettingsTransfer.snapshot(slot));
                knownLocal = flags().getString("fingerprint_" + scope, "");
                knownSent = flags().getString("sent_" + scope, "");
            }
        }

        private static String pending(String before, String known, String current) {
            return !current.equals(before) || (!known.isEmpty() && !current.equals(known))
                    ? known.isEmpty() ? before : known : null;
        }

        void prepare() throws Exception {
            prepared = false;
            UnigramSettingsSync.Selection current = UnigramSettingsTransfer.selection();
            if (!selection.categories.equals(current.categories) || !selection.fields.equals(current.fields)) throw UnigramSyncWire.failed();
            pendingLocal = pending(local, knownLocal, fingerprint(UnigramSettingsTransfer.syncSnapshot(slot)));
            pendingSent = pending(sent, knownSent, fingerprint(UnigramSettingsTransfer.snapshot(slot)));
            prepared = true;
        }

        void apply(String scope, String head) throws Exception {
            if (!prepared) throw UnigramSyncWire.failed();
            baseline(scope, head, pendingLocal != null ? pendingLocal : fingerprint(UnigramSettingsTransfer.syncSnapshot(slot)),
                    pendingSent != null ? pendingSent : fingerprint(UnigramSettingsTransfer.snapshot(slot)));
        }
    }

    static final class Head {
        final String raw, generation, hash, prefix;
        final int chunks, bytes;
        Head(String raw) throws Exception { this(raw, HEAD_KEY); }
        Head(String raw, String prefix) throws Exception {
            this.prefix = prefix;
            if (raw == null || raw.length() > 4096) throw UnigramSyncWire.failed();
            JSONObject value = new JSONObject(raw);
            if (!(value.opt("generation") instanceof String) || !(value.opt("sha256") instanceof String)) throw UnigramSyncWire.failed();
            generation = value.getString("generation"); hash = value.getString("sha256");
            chunks = integer(value, "chunks"); bytes = integer(value, "bytes");
            if (value.length() != 5 || integer(value, "version") != 1 || !generation.matches("[a-f0-9]{32}")
                    || !hash.matches("[a-f0-9]{64}") || bytes < 160 || bytes > MAX_BYTES
                    || chunks < 1 || chunks > MAX_CHUNKS || chunks != ((bytes + 2) / 3 * 4 + CHUNK_SIZE - 1) / CHUNK_SIZE) throw UnigramSyncWire.failed();
            this.raw = raw;
        }
        static int integer(JSONObject value, String key) throws Exception {
            Object raw = value.get(key);
            if (!(raw instanceof Integer) && !(raw instanceof Long)) throw UnigramSyncWire.failed();
            long result = ((Number) raw).longValue();
            if (result < 0 || result > Integer.MAX_VALUE) throw UnigramSyncWire.failed();
            return (int) result;
        }
        String key(int index) { return prefix + "_" + generation + "_" + index; }
        ArrayList<String> keys() {
            ArrayList<String> result = new ArrayList<>();
            for (int i = 0; i < chunks; ++i) result.add(key(i));
            return result;
        }
    }

    public static final class Operation {
        private final int slot;
        private final String action;
        private final Progress progress;
        private Callback callback;
        private char[] password;
        private UnigramSettingsFile.Account account;
        private String accountScope, previous = "", encoded, fingerprint;
        private Head remote, outgoing;
        private TLRPC.InputUser bot;
        private int request;
        private volatile boolean finished;
        private boolean publishing, wroteChunks, automaticUpload;
        private String readingPrefix = HEAD_KEY;
        private final boolean background;
        private String localAtStart, sentFingerprint;
        private long floodWait;
        private final Runnable timeout = () -> fail("timeout");
        private final Runnable deadline = () -> fail("timeout");
        private final Runnable networkLease = this::refreshBackgroundNetwork;

        Operation(int slot, String action, char[] password, Progress progress, Callback callback) {
            this.slot = slot; this.action = action; this.password = password;
            this.progress = progress; this.callback = callback;
            background = "check_background".equals(action);
            automaticUpload = background || "check".equals(action) || "automatic".equals(action);
        }

        private boolean valid() {
            if (finished) return false;
            try {
                if (UserConfig.selectedAccount == slot && UserConfig.getInstance(slot).isClientActivated()
                        && account.matches(UnigramSettingsTransfer.account(slot))
                        && (!automaticUpload || background || !ApplicationLoader.mainInterfacePaused)) return true;
            } catch (Exception unavailable) { }
            fail("paused");
            return false;
        }

        private void start() {
            try {
                account = UnigramSettingsTransfer.account(slot); accountScope = scope(slot);
                if (!valid()) return;
                if (account.test) { fail("test_backend"); return; }
                if (!"delete".equals(action) && password == null) {
                    String value = UnigramSecretStore.get(ApplicationLoader.applicationContext, "bot_sync_" + accountScope);
                    if (value == null) { fail("password_required"); return; }
                    password = value.toCharArray();
                }
                if (password != null && (password.length < 8 || password.length > 1024)) { fail("password_required"); return; }
                if (automaticUpload || "enable_receive".equals(action)) {
                    localAtStart = UnigramBotSync.fingerprint(UnigramSettingsTransfer.syncSnapshot(slot));
                    if (!receiveEnabled(slot) && !"enable_receive".equals(action)
                            && UnigramBotSync.fingerprint(UnigramSettingsTransfer.snapshot(slot)).equals(flags().getString("sent_" + accountScope, ""))) {
                        finish("up_to_date", null); return;
                    }
                }
                AndroidUtilities.runOnUIThread(deadline, background ? 120000 : 300000);
                update("reading", 0, 0);
                TLRPC.User user = MessagesController.getInstance(slot).getUser(BOT_ID);
                if (user != null && user.bot && user.access_hash != 0) { bot = MessagesController.getInstance(slot).getInputUser(user); cleanupThenReady(); }
                else {
                    TLRPC.TL_contacts_resolveUsername resolve = new TLRPC.TL_contacts_resolveUsername(); resolve.username = BOT_NAME;
                    request(resolve, response -> {
                        if (!(response instanceof TLRPC.TL_contacts_resolvedPeer)) { fail("bot_unavailable"); return; }
                        TLRPC.TL_contacts_resolvedPeer result = (TLRPC.TL_contacts_resolvedPeer) response;
                        if (!(result.peer instanceof TLRPC.TL_peerUser) || result.peer.user_id != BOT_ID) { fail("bot_unavailable"); return; }
                        for (TLRPC.User resolved : result.users) {
                            if (resolved.id != BOT_ID || !resolved.bot || resolved.access_hash == 0) continue;
                            MessagesController.getInstance(slot).putUsers(result.users, false);
                            bot = MessagesController.getInstance(slot).getInputUser(resolved); cleanupThenReady(); return;
                        }
                        fail("bot_unavailable");
                    });
                }
            } catch (Exception | LinkageError unavailable) { fail("secure_store_failed"); }
        }

        private void update(String stage, int current, int total) { if (progress != null) progress.update(stage, current, total); }

        private void ready() throws Exception {
            if ("delete".equals(action)) {
                remove(new ArrayList<>(java.util.Arrays.asList(HEAD_KEYS)), () -> invoke("getStorageKeys", new JSONObject(), data -> {
                    JSONArray values = new JSONArray(data);
                    if (values.length() > 1024) throw UnigramSyncWire.failed();
                    ArrayList<String> keys = new ArrayList<>();
                    for (int i = 0; i < values.length(); ++i) {
                        Object raw = values.get(i);
                        if (!(raw instanceof String) || ((String) raw).length() > 128) throw UnigramSyncWire.failed();
                        String key = (String) raw;
                        if (java.util.Arrays.asList(HEAD_KEYS).contains(key) || key.matches("nx_settings_v[123]_[a-f0-9]{32}_([0-9]|[1-9][0-9])")) keys.add(key);
                    }
                    remove(keys, () -> { saveCleanup(new ArrayList<>()); finish("deleted", null); });
                }));
            } else readHead(raw -> {
                previous = raw;
                if (raw.isEmpty()) {
                    if ("receive".equals(action)) { fail("empty"); return; }
                    if (automaticUpload || "enable_receive".equals(action)) { automaticPrepared(null); return; }
                    prepared(null);
                } else {
                    remote = new Head(raw, readingPrefix);
                    if (automaticUpload || "enable_receive".equals(action)) {
                        String known = flags().getString("head_" + accountScope, "");
                        if (raw.equals(known) && !"enable_receive".equals(action)) { automaticPrepared(null); return; }
                        if (!"enable_receive".equals(action) && raw.equals(flags().getString("blocked_head_" + accountScope, ""))
                                && localAtStart.equals(flags().getString("blocked_fingerprint_" + accountScope, ""))) {
                            fail(flags().getString("blocked_result_" + accountScope, "review_required")); return;
                        }
                    }
                    readChunks(0, new StringBuilder(), file -> recheck(() -> decrypt(file)));
                }
            });
        }

        private void readHead(JsonCallback done) throws Exception {
            get(new ArrayList<>(java.util.Arrays.asList(HEAD_KEYS)), value -> {
                readingPrefix = HEAD_KEY;
                for (String prefix : HEAD_KEYS) {
                    String raw = value.optString(prefix, "");
                    if (!raw.isEmpty()) { readingPrefix = prefix; done.complete(raw); return; }
                }
                done.complete("");
            });
        }

        private interface Values { void complete(JSONObject values) throws Exception; }
        private interface BytesCallback { void complete(byte[] bytes) throws Exception; }
        private interface Step { void run() throws Exception; }

        private void get(ArrayList<String> keys, Values done) throws Exception {
            invoke("getStorageValues", new JSONObject().put("keys", new JSONArray(keys)), data -> {
                JSONObject values = new JSONObject(data);
                if (values.length() > keys.size()) throw UnigramSyncWire.failed();
                for (String key : keys) {
                    Object raw = values.opt(key);
                    if (raw != null && raw != JSONObject.NULL && (!(raw instanceof String) || ((String) raw).length() > 4096)) throw UnigramSyncWire.failed();
                }
                done.complete(values);
            });
        }

        private void readChunks(int offset, StringBuilder data, BytesCallback done) throws Exception {
            int end = Math.min(remote.chunks, offset + BATCH_SIZE);
            ArrayList<String> keys = new ArrayList<>();
            for (int i = offset; i < end; ++i) keys.add(remote.key(i));
            get(keys, values -> {
                for (int i = offset; i < end; ++i) {
                    Object raw = values.opt(remote.key(i));
                    if (!(raw instanceof String)) throw UnigramSyncWire.failed();
                    String part = (String) raw;
                    int expected = i + 1 == remote.chunks ? (remote.bytes + 2) / 3 * 4 - i * CHUNK_SIZE : CHUNK_SIZE;
                    if (part.length() != expected) throw UnigramSyncWire.failed();
                    data.append(part);
                }
                if (end < remote.chunks) readChunks(end, data, done);
                else {
                    byte[] file = UnigramSyncWire.unb64(data.toString());
                    if (file.length != remote.bytes || !digest(file).equals(remote.hash)) throw UnigramSyncWire.failed();
                    done.complete(file);
                }
            });
        }

        private static String digest(byte[] file) throws Exception {
            return UnigramSyncWire.hex(MessageDigest.getInstance("SHA-256").digest(file));
        }

        private void recheck(Step done) throws Exception {
            readHead(raw -> { if (!raw.equals(previous)) fail("cloud_changed"); else done.run(); });
        }

        private void decrypt(byte[] file) {
            if (!CRYPTO_BUSY.compareAndSet(false, true)) { Arrays.fill(file, (byte) 0); fail("busy"); return; }
            update("decrypting", 0, 0);
            char[] copy = password.clone();
            WORKER.execute(() -> {
                UnigramSettingsFile.Document document = null;
                try { if (!finished) document = UnigramSettingsFile.importEncrypted(new ByteArrayInputStream(file), copy); }
                catch (Exception | LinkageError invalid) { }
                finally { Arrays.fill(copy, '\0'); Arrays.fill(file, (byte) 0); CRYPTO_BUSY.set(false); }
                UnigramSettingsFile.Document result = document;
                AndroidUtilities.runOnUIThread(() -> {
                    if (!valid()) return;
                    if (result == null || !result.account.matches(account)) { if (automaticUpload) block("decrypt_failed"); else fail("decrypt_failed"); return; }
                    try {
                        if (automaticUpload || "enable_receive".equals(action)) automaticPrepared(result);
                        else prepared(result);
                    } catch (Exception | LinkageError invalid) { fail("invalid_data"); }
                });
            });
        }

        private void automaticPrepared(UnigramSettingsFile.Document document) throws Exception {
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                if (!valid()) return;
                String current = UnigramBotSync.fingerprint(UnigramSettingsTransfer.syncSnapshot(slot));
                String saved = flags().getString("fingerprint_" + accountScope, localAtStart);
                boolean localChanged = !current.equals(saved);
                boolean changedDuringRead = !current.equals(localAtStart);
                boolean remoteChanged = !previous.isEmpty() && !previous.equals(flags().getString("head_" + accountScope, ""));
                if (document != null) {
                    UnigramSettingsFile.Preview preview = UnigramSettingsTransfer.preview(slot, document, java.util.Collections.emptySet());
                    Set<String> approved = new HashSet<>();
                    for (UnigramSettingsFile.Change change : preview.changes)
                        if (change.group == UnigramSettingsFile.Group.PREFERENCES) approved.add(change.id);
                    if ((localChanged || changedDuringRead) && remoteChanged && !approved.isEmpty()) {
                        block("review_required"); return;
                    }
                    if (receiveEnabled(slot) || "enable_receive".equals(action)) {
                        if (changedDuringRead && !approved.isEmpty()) { block("review_required"); return; }
                        UnigramSettingsTransfer.apply(slot, preview, approved);
                        current = UnigramBotSync.fingerprint(UnigramSettingsTransfer.syncSnapshot(slot));
                    }
                }
                if ("enable_receive".equals(action)) {
                    baseline(accountScope, previous, current, UnigramBotSync.fingerprint(UnigramSettingsTransfer.snapshot(slot)));
                    if (!flags().edit().putBoolean("receive_" + accountScope, true).commit()) throw UnigramSyncWire.failed();
                    UnigramSyncJobService.update(); finish("receive_on", null); return;
                }
                if (enabled(slot) && !UnigramBotSync.fingerprint(UnigramSettingsTransfer.snapshot(slot)).equals(flags().getString("sent_" + accountScope, ""))
                        && !(document != null && receiveEnabled(slot) && !localChanged)) { prepared(null); return; }
                if (document != null || previous.isEmpty()) baseline(accountScope, previous, current, UnigramBotSync.fingerprint(UnigramSettingsTransfer.snapshot(slot)));
                finish(document != null ? "synced" : "up_to_date", null);
            }
        }

        private void block(String reason) {
            try { flags().edit().putString("blocked_head_" + accountScope, previous)
                    .putString("blocked_fingerprint_" + accountScope, localAtStart)
                    .putString("blocked_result_" + accountScope, reason).commit(); }
            catch (Exception unavailable) { }
            fail(reason);
        }

        private void prepared(UnigramSettingsFile.Document document) throws Exception {
            if ("receive".equals(action)) { finish("received", document); return; }
            UnigramSettingsFile.Document snapshot = UnigramSettingsTransfer.snapshot(slot);
            fingerprint = UnigramBotSync.fingerprint(UnigramSettingsTransfer.syncSnapshot(slot));
            sentFingerprint = UnigramBotSync.fingerprint(snapshot);
            if (!CRYPTO_BUSY.compareAndSet(false, true)) { fail("busy"); return; }
            update("encrypting", 0, 0);
            char[] copy = password.clone();
            WORKER.execute(() -> {
                byte[] file = null;
                try { if (!finished) file = UnigramSettingsFile.exportEncrypted(snapshot, copy); }
                catch (Exception | LinkageError invalid) { }
                finally { Arrays.fill(copy, '\0'); CRYPTO_BUSY.set(false); }
                byte[] result = file;
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        if (!valid()) return;
                        if (result == null) { fail("encrypt_failed"); return; }
                        if (result.length > MAX_BYTES) { fail("too_large"); return; }
                        if ("configure".equals(action)) {
                            UnigramSecretStore.put(ApplicationLoader.applicationContext, "bot_sync_" + accountScope, new String(password));
                            if (!flags().edit().remove("blocked_head_" + accountScope).remove("blocked_fingerprint_" + accountScope)
                                    .remove("blocked_result_" + accountScope).remove("retry_" + accountScope).remove("failures_" + accountScope).commit()) throw UnigramSyncWire.failed();
                            finish("configured", null); return;
                        }
                        encoded = UnigramSyncWire.b64(result);
                        outgoing = new Head(new JSONObject().put("version", 1).put("generation", UnigramSyncWire.id())
                                .put("chunks", (encoded.length() + CHUNK_SIZE - 1) / CHUNK_SIZE).put("bytes", result.length)
                                .put("sha256", digest(result)).toString());
                        writeChunk(0);
                    } catch (Exception | LinkageError invalid) { fail("secure_store_failed"); }
                    finally { if (result != null) Arrays.fill(result, (byte) 0); }
                });
            });
        }

        private void writeChunk(int index) throws Exception {
            if (index == outgoing.chunks) {
                recheck(() -> {
                    publishing = true;
                    put(HEAD_KEY, outgoing.raw, () -> {
                        if (remote != null) rememberCleanup(remote);
                        baseline(accountScope, outgoing.raw, fingerprint, sentFingerprint);
                        if ("enable".equals(action) && !flags().edit().putBoolean(accountScope, true).commit()) {
                            flags().edit().putBoolean(accountScope, false).commit(); finish("saved_auto_failed", null); return;
                        }
                        UnigramSyncJobService.update();
                        finish("enable".equals(action) ? "automatic_on" : "saved", null);
                    });
                });
                return;
            }
            update("uploading", index + 1, outgoing.chunks);
            wroteChunks = true;
            put(outgoing.key(index), encoded.substring(index * CHUNK_SIZE, Math.min(encoded.length(), (index + 1) * CHUNK_SIZE)), () -> writeChunk(index + 1));
        }

        private void put(String key, String value, Step done) throws Exception {
            invoke("saveStorageValue", new JSONObject().put("key", key).put("value", value), data -> {
                if (!"true".equals(data.trim())) throw UnigramSyncWire.failed();
                done.run();
            });
        }

        private void remove(ArrayList<String> keys, Step done) throws Exception {
            if (keys.isEmpty()) { done.run(); return; }
            int count = Math.min(keys.size(), BATCH_SIZE);
            JSONArray batch = new JSONArray(keys.subList(0, count));
            invoke("deleteStorageValues", new JSONObject().put("keys", batch), data -> {
                if (!"true".equals(data.trim())) throw UnigramSyncWire.failed();
                keys.subList(0, count).clear(); remove(keys, done);
            });
        }

        private ArrayList<Head> pendingCleanup() throws Exception {
            String raw = flags().getString("cleanup_v3_" + accountScope, "[]");
            if (raw == null || raw.length() > 4096) throw UnigramSyncWire.failed();
            JSONArray values = new JSONArray(raw);
            if (values.length() > 10) throw UnigramSyncWire.failed();
            ArrayList<Head> result = new ArrayList<>();
            for (int i = 0; i < values.length(); ++i) {
                if (!(values.get(i) instanceof String)) throw UnigramSyncWire.failed();
                result.add(new Head(values.getString(i)));
            }
            return result;
        }

        private void saveCleanup(ArrayList<Head> values) throws Exception {
            JSONArray result = new JSONArray();
            for (Head value : values) result.put(value.raw);
            if (!flags().edit().putString("cleanup_v3_" + accountScope, result.toString()).commit()) throw UnigramSyncWire.failed();
        }

        private void rememberCleanup(Head value) {
            if (!HEAD_KEY.equals(value.prefix)) return;
            try {
                ArrayList<Head> values = pendingCleanup();
                for (Head old : values) if (old.generation.equals(value.generation)) return;
                values.add(value);
                if (values.size() > 10) values.remove(0);
                saveCleanup(values);
            } catch (Exception unavailable) { }
        }

        private void cleanupThenReady() throws Exception {
            if ("delete".equals(action)) { ready(); return; }
            ArrayList<Head> values = pendingCleanup();
            if (values.isEmpty()) { ready(); return; }
            readHead(raw -> {
                String generation = "";
                if (!raw.isEmpty()) {
                    try { generation = new Head(raw).generation; }
                    catch (Exception invalid) { ready(); return; }
                }
                drainCleanup(values, generation);
            });
        }

        private void drainCleanup(ArrayList<Head> values, String current) throws Exception {
            if (values.isEmpty()) { ready(); return; }
            Head value = values.get(0);
            if (value.generation.equals(current)) {
                values.remove(0); saveCleanup(values); drainCleanup(values, current); return;
            }
            update("cleaning", 0, 0);
            remove(value.keys(), () -> { values.remove(0); saveCleanup(values); drainCleanup(values, current); });
        }

        private void invoke(String method, JSONObject params, JsonCallback done) {
            TL_bots.invokeWebViewCustomMethod value = new TL_bots.invokeWebViewCustomMethod();
            value.bot = bot; value.custom_method = method; value.params = new TLRPC.TL_dataJSON(); value.params.data = params.toString();
            request(value, response -> {
                if (!(response instanceof TLRPC.TL_dataJSON)) throw UnigramSyncWire.failed();
                String data = ((TLRPC.TL_dataJSON) response).data;
                if (data == null || data.length() > 200000) throw UnigramSyncWire.failed();
                done.complete(data);
            });
        }

        private void refreshBackgroundNetwork() {
            if (!background || request == 0 || !valid()) return;
            // Telegram suspends its background network after 10 seconds.
            // Renew it only while this RPC is outstanding, within our deadlines.
            try {
                ConnectionsManager.getInstance(slot).resumeNetworkMaybe();
                AndroidUtilities.runOnUIThread(networkLease, 8000);
            } catch (Exception | LinkageError unavailable) { fail("telegram_failed"); }
        }

        private void request(TLObject value, Reply done) {
            if (!valid()) return;
            AndroidUtilities.runOnUIThread(timeout, 45000);
            if (background) ConnectionsManager.getInstance(slot).resumeNetworkMaybe();
            request = ConnectionsManager.getInstance(slot).sendRequest(value, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                AndroidUtilities.cancelRunOnUIThread(timeout);
                AndroidUtilities.cancelRunOnUIThread(networkLease); request = 0;
                if (!valid()) return;
                if (error != null) {
                    boolean limited = error.text != null && error.text.startsWith("FLOOD_WAIT");
                    if (limited) try {
                        long seconds = Long.parseLong(error.text.substring(error.text.lastIndexOf('_') + 1));
                        if (seconds > 0 && seconds <= Long.MAX_VALUE / 1000) floodWait = seconds * 1000;
                    } catch (RuntimeException invalid) { }
                    fail(limited ? "flood_wait" : "telegram_failed"); return;
                }
                try { done.complete(response); } catch (Exception | LinkageError invalid) { fail("invalid_data"); }
            }));
            if (background && request != 0) AndroidUtilities.runOnUIThread(networkLease, 8000);
        }

        public void cancel() { fail("paused"); }
        private void fail(String reason) {
            if (finished) return;
            if (request != 0) ConnectionsManager.getInstance(slot).cancelRequest(request, true);
            request = 0;
            if (wroteChunks && !publishing && outgoing != null && account != null) {
                try { if (account.matches(UnigramSettingsTransfer.account(slot))) rememberCleanup(outgoing); } catch (Exception unavailable) { }
            }
            finish(reason, null);
        }
        private void finish(String reason, UnigramSettingsFile.Document document) {
            if (finished) return;
            finished = true;
            AndroidUtilities.cancelRunOnUIThread(timeout); AndroidUtilities.cancelRunOnUIThread(deadline);
            AndroidUtilities.cancelRunOnUIThread(networkLease);
            if (request != 0) ConnectionsManager.getInstance(slot).cancelRequest(request, true);
            request = 0;
            if (password != null) Arrays.fill(password, '\0'); password = null; encoded = null;
            if (active == this) active = null;
            lastStatus = reason;
            if (accountScope != null) {
                long now = System.currentTimeMillis();
                boolean success = "saved".equals(reason) || "synced".equals(reason) || "up_to_date".equals(reason)
                        || "automatic_on".equals(reason) || "receive_on".equals(reason) || "received".equals(reason);
                SharedPreferences.Editor edit = flags().edit().putString("result_" + accountScope, reason);
                if ((automaticUpload && !"paused".equals(reason)) || success || floodWait > 0) {
                    edit.putLong("checked_" + accountScope, now);
                    int failures = success ? 0 : Math.min(8, flags().getInt("failures_" + accountScope, 0) + 1);
                    long delay = success ? 0 : Math.min(86400000L, intervalMinutes(slot) * 60000L * (1L << failures));
                    delay = Math.max(delay, floodWait);
                    edit.putInt("failures_" + accountScope, failures)
                            .putLong("retry_" + accountScope, delay > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + delay);
                }
                if (!edit.commit()) { reason = "secure_store_failed"; lastStatus = reason; }
            }
            notifyStatus();
            Callback done = callback; callback = null;
            Result result = new Result(reason, document);
            if (document != null && done != null) {
                String originScope = accountScope, head = previous;
                UnigramSettingsFile.Account originAccount = account;
                reviews.add(originScope);
                result.reviewClosed = () -> {
                    if (!reviews.remove(originScope)) return;
                    schedule(); schedulePolling(false);
                };
                ReviewBaseline captured;
                try { captured = new ReviewBaseline(slot, originScope); }
                catch (Exception unavailable) { captured = null; }
                final ReviewBaseline review = captured;
                result.prepareApply = () -> {
                    try {
                        if (review == null || UserConfig.selectedAccount != slot || !originAccount.matches(UnigramSettingsTransfer.account(slot)) || !configured(slot)) throw UnigramSyncWire.failed();
                        review.prepare();
                    } catch (Exception unavailable) { throw new IllegalStateException("Refresh the import preview", unavailable); }
                };
                result.applied = () -> {
                    try {
                        if (UserConfig.selectedAccount != slot || !originAccount.matches(UnigramSettingsTransfer.account(slot)) || !configured(slot)) return;
                        if (review == null) throw UnigramSyncWire.failed();
                        review.apply(originScope, head);
                        if (!flags().edit().putLong("checked_" + originScope, System.currentTimeMillis()).putLong("retry_" + originScope, 0)
                                .putInt("failures_" + originScope, 0).putString("result_" + originScope, "synced").commit()) throw UnigramSyncWire.failed();
                        lastStatus = "synced"; notifyStatus();
                    } catch (Exception unavailable) { lastStatus = "secure_store_failed"; notifyStatus(); }
                };
            }
            if (done != null) done.complete(result);
            if ("saved".equals(reason) || "automatic_on".equals(reason)) schedule();
            schedulePolling(false);
        }
    }
}
