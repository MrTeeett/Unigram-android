package org.unigram.android.settings;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.ProxySOCKS5;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;
import org.json.JSONObject;
import org.unigram.android.network.UnigramNetworkGateway;
import org.unigram.shared.contracts.UnigramNetworkPolicy;
import org.unigram.shared.contracts.UnigramNetworkPurpose;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.utils.proxy.ProxySettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

final class UnigramSyncSetup implements AutoCloseable {
    interface Confirmation { void choose(boolean accept); }
    interface HostConfirmation { void show(String fingerprint, Confirmation confirmation); }
    interface PackageConfirmation { void show(Confirmation confirmation); }
    interface Callback { void complete(JSONObject preview, String code, boolean success); }
    interface Progress { void changed(String stage); }
    enum Action { INSTALL, CONNECT, UPDATE, CONFIGURE, UNINSTALL }
    static final class Options {
        String host, user, tlsHost;
        int sshPort = 22, syncPort = 18443;
        boolean blockWebPorts = true, useDev, autoUpdate, purgeData;
        int updateHours = 24;
        int account;
        Action action = Action.INSTALL;
        byte[] password, sudoPassword, keyPassword;
        byte[] identityData;
        String sshFingerprint = "", sshHostKey = "", sshAlgorithm = "";
        Uri identity;
    }
    static void wipeOptions(Options options) {
        for (byte[] value : new byte[][]{options.password, options.sudoPassword, options.keyPassword, options.identityData}) {
            if (value != null) Arrays.fill(value, (byte)0);
        }
        options.password = options.sudoPassword = options.keyPassword = options.identityData = null;
    }
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private final Options options;
    private final org.unigram.shared.contracts.UnigramSettingsFile.Account accountIdentity;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Session session;
    private volatile CountDownLatch confirmation;
    private volatile JSch client;
    private volatile ChannelSftp sftp;
    private Progress progress;
    private String remote;
    private int selectedPort;
    private String uninstallId, uninstallPin;
    private boolean removalIssued;
    private long policyGeneration;
    private boolean unsignedAccepted;
    private volatile boolean syncActive;
    private String stage = "validation";
    private String hostKeyFailure;
    private void stage(String value) {
        stage = value;
        Progress observer = progress;
        if (observer != null) AndroidUtilities.runOnUIThread(() -> { if (!closed.get()) observer.changed(value); });
    }
    void onProgress(Progress observer) { progress = observer; }

    private static final class SetupFailure extends IOException {
        final String reason;
        final int exitCode;
        SetupFailure(String reason, int exitCode) {
            super("Server setup did not complete");
            this.reason = reason;
            this.exitCode = exitCode;
        }
    }

    private static final class ErrorStream extends OutputStream {
        private final byte[] bytes = new byte[65536];
        private int size;
        private boolean overflow, closed;
        @Override public synchronized void write(int value) {
            if (closed) return;
            if (size == bytes.length) { overflow = true; return; }
            bytes[size++] = (byte)value;
        }
        @Override public synchronized void write(byte[] source, int offset, int length) {
            if (offset < 0 || length < 0 || offset > source.length - length) throw new IndexOutOfBoundsException();
            if (closed) return;
            int accepted = Math.min(length, bytes.length - size);
            System.arraycopy(source, offset, bytes, size, accepted); size += accepted;
            if (accepted != length) overflow = true;
        }
        synchronized boolean overflowed() { return overflow; }
        private boolean contains(String text) {
            byte[] pattern = text.getBytes(StandardCharsets.US_ASCII);
            for (int start = 0; start <= size - pattern.length; start++) {
                int index = 0;
                while (index < pattern.length && bytes[start+index] == pattern[index]) index++;
                if (index == pattern.length) return true;
            }
            return false;
        }
        synchronized String reason(String stage, int exitCode) {
            // Recognize bounded ASCII diagnostics without creating or exposing
            // an immutable String containing the untrusted stderr buffer.
            if (overflow) return "output_limit";
            if (contains("sudo: a password is required") || contains("incorrect password attempt")
                    || contains("not in the sudoers") || contains("sudo: command not found")
                    || contains("sudo: not found") || contains("system administration requires root")) return "sudo";
            if (contains("insufficient memory reserve")) return "server_memory";
            if (contains("automatic installation requires") || contains("cgroup v2 memory controller required")) return "server_platform";
            if (contains("expired or excessive release validity")) return "release_expired";
            if (contains("release artifact hash mismatch") || contains("invalid release signature")
                    || contains("incompatible or replayed release")) return "bundle_invalid";
            if (contains("address already in use") || contains("no available port")) return "port_busy";
            if (contains("multiple active firewall managers") || contains("explicit ingress firewalld zone required")
                    || contains("unsupported firewall manager")) return "firewall";
            if (contains("installation path already exists or cannot be inspected") || contains("a foreign unit already uses")) return "installation_exists";
            if ("download".equals(stage)) {
                if (contains("requested URL returned error: 404") || contains("release has no unique architecture checksum")) return "release_missing";
                if (contains("SSL certificate problem") || contains("certificate verification failed")) return "download_tls";
                if (contains("VPS needs ")) return "download_tools";
                if (exitCode == 65) return "bundle_invalid";
            }
            return exitCode < 0 ? "ssh_disconnected" : "command_failed";
        }
        @Override public synchronized void close() {
            closed = true; Arrays.fill(bytes, (byte)0); size = 0;
        }
    }

    UnigramSyncSetup(Options source) {
        accountIdentity = UnigramServerManagement.account(source.account);
        options = new Options(); options.host = source.host; options.user = source.user; options.tlsHost = source.tlsHost;
        options.sshPort = source.sshPort; options.syncPort = source.syncPort; options.blockWebPorts = source.blockWebPorts;
        options.identity = source.identity; options.useDev = source.useDev; options.autoUpdate = source.autoUpdate;
        options.purgeData = source.purgeData;
        options.updateHours = source.updateHours; options.action = source.action;
        options.account = source.account;
        options.password = source.password == null ? null : source.password.clone();
        options.identityData = source.identityData == null ? null : source.identityData.clone();
        options.sshFingerprint = source.sshFingerprint; options.sshHostKey = source.sshHostKey; options.sshAlgorithm = source.sshAlgorithm;
        options.sudoPassword = source.sudoPassword == null ? null : source.sudoPassword.clone();
        options.keyPassword = source.keyPassword == null ? null : source.keyPassword.clone();
    }
    private static Context context() { return ApplicationLoader.applicationContext; }
    private static SetupFailure failed() { return failed("stage_error"); }
    private static SetupFailure failed(String reason) { return new SetupFailure(reason, -1); }
    private void check() throws IOException {
        if (closed.get()) throw failed("cancelled");
        if (accountIdentity == null || !accountIdentity.matches(UnigramSettingsTransfer.account(options.account))) throw failed("policy_changed");
        if (policyGeneration != UnigramServerSync.policyGeneration()) throw failed("policy_changed");
    }
    private static boolean validPassword(byte[] value) {
        if (value == null) return true;
        if (value.length > 1024) return false;
        for (byte octet : value) if (octet == '\n' || octet == '\r' || octet == 0) return false;
        return true;
    }
    private static String quote(String value) {
        if (value.indexOf('\0') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) throw new IllegalArgumentException();
        return "'" + value.replace("'", "'\\''") + "'";
    }
    private void report(Callback callback, JSONObject preview, String code, boolean success) {
        AndroidUtilities.runOnUIThread(() -> callback.complete(preview, code, success));
    }
    private void reportFailure(Callback callback, Exception failure) {
        Map<String, Object> details = new HashMap<>();
        details.put("setup_error", failureReason(failure));
        details.put("setup_stage", stage);
        if (failure instanceof SetupFailure && ((SetupFailure)failure).exitCode >= 0) {
            details.put("setup_exit_code", ((SetupFailure)failure).exitCode);
        }
        report(callback, new JSONObject(details), null, false);
    }
    private static String failureReason(Exception failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
            if (cause instanceof SetupFailure) return ((SetupFailure)cause).reason;
            if (cause instanceof UnknownHostException) return "ssh_dns";
            if (cause instanceof SocketTimeoutException) return "ssh_timeout";
            if (cause instanceof ConnectException || cause instanceof NoRouteToHostException) return "ssh_unreachable";
            String message = cause.getMessage();
            if (message == null) continue;
            // Only fixed identifiers are returned. Exception messages can
            // contain private information and must not reach the UI or logs.
            if (message.contains("ProxySOCKS5")) return "proxy_connection";
            if (message.contains("Auth fail") || message.contains("USERAUTH fail")) return "ssh_auth";
            if (message.contains("Algorithm negotiation fail")) return "ssh_algorithms";
            if (message.contains("reject HostKey") || message.contains("HostKey has been changed")) return "host_key_changed";
            if (message.contains("session is down") || message.contains("session is not connected")
                    || message.contains("connection is closed by foreign host")) return "ssh_disconnected";
        }
        return "stage_error";
    }
    void prepare(HostConfirmation ask, PackageConfirmation unsignedWarning, Callback callback) {
        policyGeneration = UnigramServerSync.policyGeneration();
        WORKER.execute(() -> {
            try {
                boolean usesSyncPort = options.action == Action.INSTALL || options.action == Action.CONNECT;
                if (options.host == null || !options.host.matches("[A-Za-z0-9.:-]{1,253}") || options.user == null || !options.user.matches("[A-Za-z0-9_-]{1,64}")
                        || options.sshPort < 1 || options.sshPort > 65535
                        || usesSyncPort && (options.syncPort < 0 || options.syncPort > 65535 || options.syncPort == options.sshPort
                        || options.blockWebPorts && (options.syncPort == 80 || options.syncPort == 443))
                        || !validPassword(options.password) || !validPassword(options.sudoPassword)
                        || options.updateHours < 1 || options.updateHours > 720
                        || options.tlsHost == null || !options.tlsHost.matches("[A-Za-z0-9.:-]{1,253}")) throw failed();
                connect(ask);
                if (options.action == Action.CONFIGURE || options.action == Action.UNINSTALL) {
                    authorizeOwner("/opt/nx-syncd/current/nx-syncctl", ask);
                }
                if (options.action != Action.UPDATE) rememberOptions();
                if (options.action == Action.UNINSTALL) {
                    stage("uninstall_preflight");
                    JSONObject status = exec("/opt/nx-syncd/current/nx-syncctl status");
                    JSONObject installation = status.getJSONObject("installation");
                    uninstallId = installation.getString("installation_id");
                    uninstallPin = installation.getString("pin");
                    if (uninstallId.isEmpty() || uninstallPin.isEmpty() || !"installed".equals(installation.getString("state"))
                            || !"complete".equals(status.getJSONObject("operation").getString("stage"))) throw failed("operation_pending");
                    report(callback, new JSONObject().put("uninstall_operation", true).put("purge_data", options.purgeData)
                            .put("version", installation.getString("version")).put("listen", installation.getJSONObject("config").getString("listen")), null, true);
                    return;
                }
                if (options.action == Action.INSTALL || options.action == Action.UPDATE || options.action == Action.CONFIGURE && options.autoUpdate) {
                    stage("installer_confirmation");
                    CountDownLatch wait = new CountDownLatch(1); confirmation = wait;
                    AtomicBoolean answered = new AtomicBoolean(), accepted = new AtomicBoolean();
                    AndroidUtilities.runOnUIThread(() -> unsignedWarning.show(answer -> {
                        if (answered.compareAndSet(false, true)) { accepted.set(answer); wait.countDown(); }
                    }));
                    if (!wait.await(120, TimeUnit.SECONDS)) throw failed("confirmation_timeout");
                    if (!accepted.get()) throw failed("cancelled");
                    check(); confirmation = null; unsignedAccepted = true;
                }
                if (options.action == Action.CONFIGURE) {
                    stage("update_settings");
                    JSONObject response = exec(settingsCommand("/opt/nx-syncd/current/nx-syncctl"));
                    response.put("maintenance_complete", true).put("settings_only", true);
                    report(callback, response, null, true); close(); return;
                }
                if (options.action == Action.CONNECT) {
                    recoverAccount();
                    report(callback, new JSONObject().put("root_connected", true), null, true); close(); return;
                }
                remote = "/tmp/unigram-sync-setup-" + UnigramSyncWire.id();
                stage("bootstrap_upload");
                sftp = (ChannelSftp)session.openChannel("sftp"); sftp.connect(10000);
                check();
                sftp.mkdir(remote); sftp.chmod(0700, remote);
                stage("bootstrap_resource");
                try (InputStream script = context().getAssets().open("unigram_sync_bootstrap")) {
                    stage("bootstrap_upload");
                    sftp.put(script, remote+"/bootstrap-online");
                }
                sftp.chmod(0600, remote+"/bootstrap-online");
                stage("download");
                exec("sh "+quote(remote+"/bootstrap-online")+" "+channel()+" "+quote(remote), false);
                boolean update = options.action == Action.UPDATE;
                if (update) {
                    authorizeOwner(remote+"/nx-syncctl", ask); rememberOptions();
                }
                stage("preflight");
                JSONObject preview = exec(command(update ? "update-preflight" : "preflight", options.syncPort));
                if (!update) {
                    String proposed = preview.getString("proposed_listen");
                    selectedPort = Integer.parseInt(proposed.substring(proposed.lastIndexOf(':')+1));
                    if (selectedPort <= 0 || selectedPort == options.sshPort) throw failed();
                    preview.put("sync_port", selectedPort);
                }
                preview.put("channel", channel()).put("update_operation", update);
                report(callback, preview, null, true);
            } catch (Exception unavailable) { reportFailure(callback, unavailable); close(); }
        });
    }
    void install(Callback callback) {
        WORKER.execute(() -> {
            boolean pauseRequested = false;
            try {
                if (options.action == Action.UNINSTALL) {
                    stage("uninstall"); check();
                    if (uninstallId == null || uninstallPin == null) throw failed();
                    JSONObject current = exec("/opt/nx-syncd/current/nx-syncctl status");
                    JSONObject installation = current.getJSONObject("installation");
                    if (!uninstallId.equals(installation.getString("installation_id")) || !uninstallPin.equals(installation.getString("pin"))
                            || !"installed".equals(installation.getString("state"))
                            || !"complete".equals(current.getJSONObject("operation").getString("stage"))) throw failed("operation_pending");
                    removalIssued = true;
                    JSONObject removed = exec("/opt/nx-syncd/current/nx-syncctl uninstall"+(options.purgeData ? " --purge-data" : ""));
                    if (!(options.purgeData ? "purged" : "removed_data_retained").equals(removed.getString("state"))
                            || !uninstallId.equals(removed.getString("installation_id")) || !(options.purgeData ? "" : uninstallPin).equals(removed.getString("pin"))) throw failed("response_invalid");
                    Map<String, Object> result = new HashMap<>();
                    result.put("maintenance_complete", true); result.put("uninstalled", true); result.put("purged", options.purgeData);
                    pauseRequested = true;
                    // Persist the matching connection's pause even if its screen
                    // is destroyed before the operation's result is rendered.
                    UnigramServerSync.pauseForServer(options.account, uninstallPin, paused -> {
                        result.put("paused", "paused".equals(paused.message));
                        result.put("pause_failed", "unavailable".equals(paused.message));
                        report(callback, new JSONObject(result), null, true);
                    });
                    return;
                }
                stage(options.action == Action.UPDATE ? "update" : "install");
                check(); if (remote == null) throw failed();
                if (options.action == Action.UPDATE) {
                    JSONObject result = exec(command("update", 0));
                    boolean updated = !result.has("updated") || result.getBoolean("updated");
                    stage("update_settings");
                    exec(settingsCommand(quote(remote+"/nx-syncctl")));
                    rememberOptions(); cleanup();
                    report(callback, new JSONObject().put("maintenance_complete", true).put("updated", updated), null, true);
                } else {
                    if (selectedPort == 0) throw failed();
                    JSONObject response = exec(command("setup", selectedPort));
                    String code = response.getString("connection_code");
                    rememberOptions(); cleanup();
                    stage("recovery_connect");
                    UnigramServerSync.Result connected = awaitSync(done -> UnigramServerSync.connect(options.account, code, done));
                    if (!"connected".equals(connected.message)) throw failed(connected.message);
                    recoverAccount();
                    report(callback, new JSONObject().put("root_connected", true), null, true);
                }
            } catch (Exception unavailable) { reportFailure(callback, unavailable); }
            finally {
                // A lost SSH acknowledgement can leave removal completed remotely.
                if (removalIssued && !pauseRequested) UnigramServerSync.pauseForServer(options.account, uninstallPin, null);
                close();
            }
        });
    }
    private interface SyncAction { void start(UnigramServerSync.Callback callback); }
    private UnigramServerSync.Result awaitSync(SyncAction action) throws Exception {
        CountDownLatch wait = new CountDownLatch(1);
        AtomicReference<UnigramServerSync.Result> result = new AtomicReference<>();
        syncActive = true;
        try {
            action.start(value -> { result.set(value); wait.countDown(); });
            long deadline = android.os.SystemClock.elapsedRealtime() + 120000;
            while (!wait.await(200, TimeUnit.MILLISECONDS)) {
                check();
                if (android.os.SystemClock.elapsedRealtime() > deadline) throw failed("connection_timeout");
            }
            check();
            if (result.get() == null) throw failed();
            return result.get();
        } finally { syncActive = false; }
    }
    private JSONObject recoveryCommand(String command, JSONObject payload) throws Exception {
        byte[] bytes = UnigramSyncWire.utf8(payload.toString());
        try { return exec("/opt/nx-syncd/current/nx-syncctl " + command, true, bytes); }
        finally { Arrays.fill(bytes, (byte)0); }
    }
    private void recoverAccount() throws Exception {
        stage("account_recovery");
        JSONObject remote = recoveryCommand("account-recovery", new JSONObject().put("account_scope", UnigramSyncWire.accountScope(accountIdentity)));
        int port = selectedPort != 0 ? selectedPort : options.syncPort;
        if (port == 0) {
            String listen = remote.getString("listen");
            port = Integer.parseInt(listen.substring(listen.lastIndexOf(':')+1));
        }
        if (port < 1 || port > 65535 || port == options.sshPort) throw failed("connection_port");
        String origin = "https://" + (options.tlsHost.contains(":") ? "["+options.tlsHost+"]" : options.tlsHost) + ":" + port;
        UnigramServerSync.Result backup = awaitSync(done -> UnigramServerSync.recoveryBackup(options.account, accountIdentity, remote, done));
        JSONObject credential;
        if ("recovery_backup".equals(backup.message)) {
            stage("save_recovery");
            JSONObject request = new JSONObject(backup.code);
            if (!recoveryCommand("save-account-recovery", request).getBoolean("saved")) throw failed();
            credential = request.getJSONObject("proof");
        } else {
            if (!"recovery_missing".equals(backup.message)) throw failed("recovery_invalid");
            if (!remote.has("backup")) throw failed("recovery_not_configured");
            UnigramServerSync.Result prepared = awaitSync(done -> UnigramServerSync.prepareRecovery(options.account, accountIdentity, remote, origin, done));
            if (!"recovery_prepared".equals(prepared.message)) throw failed("recovery_invalid");
            stage("recover_device");
            credential = recoveryCommand("recover-device", new JSONObject(prepared.code));
        }
        stage("recovery_connect");
        String pin = remote.getString("pin");
        UnigramServerSync.Result result = awaitSync(done -> UnigramServerSync.completeRecovery(options.account, accountIdentity, credential, pin, origin, done));
        if (!"connected".equals(result.message)) throw failed(result.message);
        awaitSync(done -> UnigramServerManagement.info(options.account, done));
    }
    private String channel() { return options.useDev ? "dev" : "stable"; }
    private void authorizeOwner(String helper, HostConfirmation ask) throws Exception {
        stage("owner_authorization");
        JSONObject credential = UnigramServerManagement.credential(options.account, accountIdentity);
        byte[] proof = UnigramSyncWire.utf8(credential.toString());
        JSONObject access;
        try { access = exec(quote(helper)+" authorize-owner", true, proof); }
        finally { Arrays.fill(proof, (byte)0); }
        if (access.optBoolean("authorized")) return;
        if (!access.optBoolean("migration_required")) throw failed("owner_required");
        stage("owner_assignment");
        CountDownLatch wait = new CountDownLatch(1); confirmation = wait;
        AtomicBoolean accepted = new AtomicBoolean();
        AndroidUtilities.runOnUIThread(() -> ask.show("owner_assignment", answer -> { accepted.set(answer); wait.countDown(); }));
        if (!wait.await(120, TimeUnit.SECONDS)) throw failed("confirmation_timeout");
        check(); confirmation = null;
        if (!accepted.get()) throw failed("cancelled");
        exec(quote(helper)+" assign-owner --profile "+quote(credential.getString("profile_id")));
        proof = UnigramSyncWire.utf8(credential.toString());
        try { if (!exec(quote(helper)+" authorize-owner", true, proof).optBoolean("authorized")) throw failed("owner_required"); }
        finally { Arrays.fill(proof, (byte)0); }
    }
    private void cleanup() throws Exception {
        stage("cleanup");
        for (String name : new String[]{"nx-syncd", "nx-syncctl", "release.json", "bootstrap-online"}) sftp.rm(remote+"/"+name);
        sftp.rmdir(remote);
    }
    private String settingsCommand(String helper) {
        if (options.autoUpdate && !unsignedAccepted) throw new IllegalStateException("Unsigned updates not acknowledged");
        return helper+" update-settings --channel "+channel()+" --enabled="+options.autoUpdate+" --interval "+options.updateHours+"h"
                +(unsignedAccepted ? " --allow-unsigned" : "");
    }
    private String command(String operation, int port) {
        if (!unsignedAccepted) throw new IllegalStateException("Downloaded installer not acknowledged");
        String result = quote(remote+"/nx-syncctl")+" "+operation+" --bundle "+quote(remote)+" --channel "+channel()+" --allow-unsigned";
        if ("update".equals(operation)) return result+" --if-newer";
        if ("update-preflight".equals(operation)) return result;
        result += " --tls-host "+quote(options.tlsHost)+" --port "+port+" --block-web-ports="+options.blockWebPorts;
        if ("setup".equals(operation)) result += " --auto-update="+options.autoUpdate+" --update-interval "+options.updateHours+"h";
        return result;
    }
    private void connect(HostConfirmation ask) throws Exception {
        stage("network_policy");
        boolean proxied = MessagesController.getGlobalMainSettings().getBoolean("proxy_enabled", false);
        UnigramNetworkPurpose purpose = UnigramNetworkPurpose.SYNC_SETUP_SSH;
        if (!UnigramNetworkGateway.evaluateAttempt(new UnigramNetworkPolicy.Request(UnigramNetworkPolicy.POLICY_VERSION, purpose.wireName(),
                true, true, true, true, true, true, purpose.endpointClass(), true, proxied, proxied ? "proxy" : "direct", false)).allowed()) throw failed("network_policy");
        client = new JSch();
        String knownKey = UnigramSyncWire.hex(MessageDigest.getInstance("SHA-256").digest(UnigramSyncWire.utf8(options.host+":"+options.sshPort)));
        android.content.SharedPreferences known = context().getSharedPreferences("nx-sync-ssh-hosts", Context.MODE_PRIVATE);
        client.setHostKeyRepository(new HostKeyRepository() {
            @Override public int check(String host, byte[] key) {
                try {
                    String fingerprint = "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key), Base64.NO_WRAP | Base64.NO_PADDING);
                    String prior = known.getString(knownKey, null);
                    if (prior == null && !options.sshFingerprint.isEmpty()) prior = options.sshFingerprint;
                    if (prior != null) {
                        if (prior.equals(fingerprint)) return OK;
                        hostKeyFailure = "host_key_changed"; return CHANGED;
                    }
                    CountDownLatch wait = new CountDownLatch(1); confirmation = wait;
                    AtomicBoolean accepted = new AtomicBoolean();
                    AndroidUtilities.runOnUIThread(() -> ask.show(fingerprint, answer -> { accepted.set(answer); wait.countDown(); }));
                    if (!wait.await(120, TimeUnit.SECONDS)) { hostKeyFailure = "confirmation_timeout"; return CHANGED; }
                    if (!accepted.get() || closed.get()) { hostKeyFailure = "cancelled"; return CHANGED; }
                    if (!known.edit().putString(knownKey, fingerprint).commit()) { hostKeyFailure = "save_host_key"; return CHANGED; }
                    return OK;
                } catch (Exception unavailable) { hostKeyFailure = "host_key"; return CHANGED; }
                finally { confirmation = null; }
            }
            @Override public void add(HostKey key, UserInfo userInfo) { }
            @Override public void remove(String host, String type) { }
            @Override public void remove(String host, String type, byte[] key) { }
            @Override public String getKnownHostsRepositoryID() { return "Unigram sync server pins"; }
            // This repository stores fingerprints rather than full key rows.
            // JSch iterates this result after check() returns OK.
            @Override public HostKey[] getHostKey() { return new HostKey[0]; }
            @Override public HostKey[] getHostKey(String host, String type) { return new HostKey[0]; }
        });
        if (options.identity != null || options.identityData != null) {
            stage("ssh_key");
            byte[] bytes = options.identity != null ? bounded(context().getContentResolver().openInputStream(options.identity), 8192) : options.identityData.clone();
            try { client.addIdentity("Unigram server setup", bytes, null, options.keyPassword); }
            finally { Arrays.fill(bytes, (byte)0); }
        }
        session = client.getSession(options.user, options.host, options.sshPort);
        session.setConfig("StrictHostKeyChecking", "yes");
        session.setConfig("PreferredAuthentications", options.identity == null && options.identityData == null ? "password" : "publickey");
        session.setConfig("MaxAuthTries", "1");
        if (options.password != null) session.setPassword(options.password);
        if (proxied) {
            stage("proxy_route");
            ProxySettings selected = SharedConfig.currentProxy == null ? null : SharedConfig.currentProxy.settings;
            if (selected == null || selected.getType() != ProxySettings.Type.SOCKS5 || !selected.isValid()) throw failed("proxy_route");
            ProxySOCKS5 proxy = new ProxySOCKS5(selected.getAddress(), selected.getPort());
            proxy.setUserPasswd(selected.getUser(), selected.getPassword()); session.setProxy(proxy);
        }
        session.setTimeout(10000); session.setServerAliveInterval(30000); session.setServerAliveCountMax(2);
        stage("ssh_connect");
        check();
        try { session.connect(10000); }
        catch (Exception unavailable) {
            if (hostKeyFailure != null) throw failed(hostKeyFailure);
            throw unavailable;
        }
        check();
    }
    private JSONObject savedOptions() throws Exception {
        JSONObject saved = new JSONObject().put("host", options.host).put("user", options.user).put("tls_host", options.tlsHost)
                .put("ssh_port", options.sshPort).put("sync_port", selectedPort > 0 ? selectedPort : options.syncPort)
                .put("block_web_ports", options.blockWebPorts).put("channel", channel()).put("auto_update", options.autoUpdate).put("interval_hours", options.updateHours);
        for (int i = 0; i < 3; i++) {
            String name = new String[]{"password", "sudo_password", "key_password"}[i];
            byte[] value = new byte[][]{options.password, options.sudoPassword, options.keyPassword}[i];
            if (value != null) saved.put(name, UnigramSyncWire.b64(value));
        }
        if (options.identity != null || options.identityData != null) {
            byte[] key = options.identity != null ? bounded(context().getContentResolver().openInputStream(options.identity), 8192) : options.identityData.clone();
            try { saved.put("identity_data", UnigramSyncWire.b64(key)); } finally { Arrays.fill(key, (byte)0); }
        }
        if (session != null && session.isConnected()) {
            saved.put("ssh_host_key", session.getHostKey().getKey()).put("ssh_algorithm", session.getHostKey().getType());
            byte[] key = Base64.decode(session.getHostKey().getKey(), Base64.NO_WRAP);
            saved.put("ssh_fingerprint", "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key), Base64.NO_WRAP | Base64.NO_PADDING));
        }
        return saved;
    }
    private void rememberOptions() throws Exception {
        check(); stage("save_access");
        CountDownLatch wait = new CountDownLatch(1); confirmation = wait;
        AtomicBoolean saved = new AtomicBoolean();
        check();
        UnigramServerManagement.remember(options.account, accountIdentity, savedOptions(), result -> { saved.set("administration_saved".equals(result.message)); wait.countDown(); });
        if (!wait.await(30, TimeUnit.SECONDS) || !saved.get()) throw failed("secure_store_failed");
        check(); confirmation = null;
    }
    static void restoreOptions(Options options, JSONObject saved) throws Exception {
        if (saved.length() == 0) return;
        options.host = saved.getString("host"); options.user = saved.getString("user"); options.tlsHost = saved.getString("tls_host");
        options.sshPort = saved.getInt("ssh_port"); options.syncPort = saved.getInt("sync_port");
        options.blockWebPorts = saved.optBoolean("block_web_ports", true); options.useDev = "dev".equals(saved.optString("channel"));
        options.autoUpdate = saved.optBoolean("auto_update"); options.updateHours = saved.optInt("interval_hours", 24);
        if (saved.has("password")) options.password = UnigramSyncWire.unb64(saved.getString("password"));
        if (saved.has("sudo_password")) options.sudoPassword = UnigramSyncWire.unb64(saved.getString("sudo_password"));
        if (saved.has("key_password")) options.keyPassword = UnigramSyncWire.unb64(saved.getString("key_password"));
        if (saved.has("identity_data")) options.identityData = UnigramSyncWire.unb64(saved.getString("identity_data"));
        if (!validPassword(options.password) || !validPassword(options.sudoPassword) || !validPassword(options.keyPassword)
                || options.identityData != null && options.identityData.length > 8192) throw failed("saved_access_invalid");
        options.sshFingerprint = saved.optString("ssh_fingerprint"); options.sshHostKey = saved.optString("ssh_host_key"); options.sshAlgorithm = saved.optString("ssh_algorithm");
    }
    private JSONObject exec(String command) throws Exception { return exec(command, true); }
    private JSONObject exec(String command, boolean administrative) throws Exception { return exec(command, administrative, new byte[0]); }
    private JSONObject exec(String command, boolean administrative, byte[] payload) throws Exception {
        check();
        ChannelExec channel = (ChannelExec)session.openChannel("exec");
        byte[] password = null;
        ErrorStream errors = new ErrorStream();
        try {
            if (administrative && !"root".equals(options.user)) {
                if (options.sudoPassword != null && options.sudoPassword.length != 0) {
                    command = "sudo -S -p '' -- "+command;
                    password = Arrays.copyOf(options.sudoPassword, options.sudoPassword.length+1); password[password.length-1] = '\n';
                } else command = "sudo -n -- "+command;
            }
            if (payload.length != 0) {
                int length = password == null ? 0 : password.length;
                byte[] combined = new byte[length + payload.length];
                if (password != null) { System.arraycopy(password, 0, combined, 0, length); Arrays.fill(password, (byte)0); }
                System.arraycopy(payload, 0, combined, length, payload.length); password = combined;
            }
            channel.setCommand(command);
            channel.setInputStream(new ByteArrayInputStream(password == null ? new byte[0] : password));
            // JSch closes channel streams on disconnect. Retain diagnostics
            // until they are classified below, then wipe them in finally.
            channel.setErrStream(errors, true);
            InputStream input = channel.getInputStream(); channel.connect(10000);
            long deadline = android.os.SystemClock.elapsedRealtime()+600000;
            ByteArrayOutputStream result = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
            int pollDelay = 20;
            while (true) {
                check();
                if (android.os.SystemClock.elapsedRealtime() > deadline) throw failed("command_timeout");
                if (errors.overflowed()) throw failed("output_limit");
                if (input.available() > 0) pollDelay = 20;
                while (input.available() > 0) { int count = input.read(buffer); if (count < 0) break; if (result.size()+count > 65536) throw failed("output_limit"); result.write(buffer, 0, count); }
                if (channel.isClosed() && input.available() == 0) break;
                Thread.sleep(pollDelay);
                pollDelay = Math.min(200, pollDelay * 2);
            }
            if (errors.overflowed()) throw failed("output_limit");
            int exitCode = channel.getExitStatus();
            if (exitCode != 0) throw new SetupFailure(errors.reason(stage, exitCode), exitCode);
            try { return new JSONObject(result.toString("UTF-8")); }
            catch (org.json.JSONException invalid) { throw failed("response_invalid"); }
        } finally { channel.disconnect(); errors.close(); if (password != null) Arrays.fill(password, (byte)0); }
    }
    private static byte[] bounded(InputStream raw, int limit) throws IOException {
        if (raw == null) throw failed();
        try (InputStream input = raw) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1;) { if (bytes.size()+count > limit) throw failed(); bytes.write(buffer, 0, count); }
            return bytes.toByteArray();
        }
    }
    @Override public void close() {
        closed.set(true);
        if (syncActive) UnigramServerSync.policyChanged();
        CountDownLatch wait = confirmation; if (wait != null) wait.countDown();
        ChannelSftp transfer = sftp; if (transfer != null) transfer.disconnect();
        Session active = session; if (active != null) active.disconnect();
        if (client != null) { try { client.removeAllIdentity(); } catch (Exception unavailable) { } }
        for (byte[] bytes : new byte[][]{options.password, options.sudoPassword, options.keyPassword, options.identityData}) if (bytes != null) Arrays.fill(bytes,(byte)0);
    }
}
