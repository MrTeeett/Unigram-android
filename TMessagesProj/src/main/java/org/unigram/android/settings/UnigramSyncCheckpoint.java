package org.unigram.android.settings;

import android.system.Os;
import android.system.OsConstants;
import android.util.AtomicFile;
import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;
import org.unigram.shared.contracts.UnigramSyncClient;
import org.unigram.shared.contracts.UnigramSyncCrypto;
import org.telegram.messenger.ApplicationLoader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

final class UnigramSyncCheckpoint {
    final JSONObject metadata;
    final UnigramSyncClient.State state = new UnigramSyncClient.State();
    private final JSONObject config;
    private final String scope;
    private final String aad;
    private final AtomicFile file;
    private boolean resetLocalEdits;
    private byte[] savedDigest;

    static void remove(UnigramSettingsFile.Account account) throws Exception {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) { removeLocked(account); }
    }
    private static void removeLocked(UnigramSettingsFile.Account account) throws Exception {
        File directory = new File(ApplicationLoader.applicationContext.getNoBackupFilesDir(), "nx-sync-v1");
        if (!directory.exists()) return;
        for (String suffix : new String[]{".state", ".edits"}) {
            File path = new File(directory, UnigramSyncWire.accountScope(account) + suffix);
            new AtomicFile(path).delete();
            if (path.exists() || new File(path.getPath()+".bak").exists() || new File(path.getPath()+".new").exists()) throw UnigramSyncWire.failed();
        }
        syncDirectory(directory);
    }

    private static void syncDirectory(File directory) throws Exception {
        // O_DIRECTORY is not part of the public SDK. Check the opened descriptor
        // instead, without following links or blocking on a FIFO.
        FileDescriptor descriptor = Os.open(directory.getPath(),
                OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) throw UnigramSyncWire.failed();
            Os.fsync(descriptor);
        } finally {
            Os.close(descriptor);
        }
    }

    UnigramSyncCheckpoint(JSONObject config) throws Exception {
        this(config, false);
    }
    UnigramSyncCheckpoint(JSONObject config, boolean reset) throws Exception {
        this(config, reset, false);
    }
    static UnigramSyncCheckpoint localEdits(JSONObject config) throws Exception {
        return new UnigramSyncCheckpoint(config, false, true);
    }
    private UnigramSyncCheckpoint(JSONObject config, boolean reset, boolean edits) throws Exception {
        this.config = config;
        scope = UnigramSyncWire.accountScope(UnigramSyncWire.account(config));
        aad = scope + (edits ? "/local-edits" : "");
        resetLocalEdits = reset && !edits;
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            File directory = new File(ApplicationLoader.applicationContext.getNoBackupFilesDir(), "nx-sync-v1");
            if (!directory.isDirectory() && !directory.mkdirs()) throw UnigramSyncWire.failed();
            file = new AtomicFile(new File(directory, scope + (edits ? ".edits" : ".state")));
            if (reset) {
                metadata = initialMetadata(config);
                return;
            }
            JSONObject loaded;
            byte[] sealed = null, plaintext = null;
            try (InputStream input = file.openRead()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (bytes.size() + count > 8388608) throw UnigramSyncWire.failed();
                    bytes.write(buffer, 0, count);
                }
                sealed = bytes.toByteArray();
                plaintext = UnigramSyncWire.crypt(config, "local_key", 3, UnigramSyncWire.utf8(aad), sealed, false);
                loaded = new JSONObject(new String(plaintext, java.nio.charset.StandardCharsets.UTF_8));
                if (loaded.getInt("version") != 1) throw UnigramSyncWire.failed();
                if (loaded.has("mode_epoch") && UnigramSyncWire.number(loaded, "mode_epoch") != UnigramSyncWire.number(config, "mode_epoch")) {
                    loaded = initialMetadata(config);
                } else {
                    state.merge(UnigramSyncClient.decode(UnigramSyncWire.unb64(loaded.getString("entries")), UnigramSyncWire.account(config)));
                    state.counter = Math.max(state.counter, UnigramSyncWire.number(loaded, "counter"));
                    for (Map.Entry<String, UnigramSyncClient.Entry> entry : UnigramSyncClient.decode(UnigramSyncWire.unb64(loaded.getString("observed")), UnigramSyncWire.account(config)).entrySet()) {
                        state.observed.put(entry.getKey(), entry.getValue().value);
                    }
                    savedDigest = UnigramSyncCrypto.hash(plaintext);
                }
            } catch (FileNotFoundException missing) {
                if (file.getBaseFile().exists()) throw UnigramSyncWire.failed();
                loaded = initialMetadata(config);
            } finally {
                if (sealed != null) Arrays.fill(sealed, (byte)0);
                if (plaintext != null) Arrays.fill(plaintext, (byte)0);
            }
            metadata = loaded;
        }
    }
    private static JSONObject initialMetadata(JSONObject config) throws Exception {
        return new JSONObject().put("version", 1).put("revision", "0").put("sequence", "0")
                .put("control_revision", "0").put("cursors", new JSONObject()).put("review", true)
                .put("mode_epoch", config.getString("mode_epoch"));
    }
    void save() throws Exception {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) { saveLocked(); }
    }
    void replayLocalEdits(UnigramSettingsFile.Document local) throws Exception {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            UnigramSyncCheckpoint edits = localEdits(config);
            if (edits.state.entries.isEmpty()) return;
            state.replayLocalEdits(edits.state.entries, local, config.getString("device_id"));
            save();
            new UnigramSyncCheckpoint(config, true, true).save();
        }
    }
    private void saveLocked() throws Exception {
        metadata.put("mode_epoch", config.getString("mode_epoch"));
        UnigramSettingsFile.Account account = UnigramSyncWire.account(config);
        byte[] entries = UnigramSyncClient.encode(account, UnigramSettingsSync.Platform.ANDROID, state.entries);
        Map<String, UnigramSyncClient.Entry> observed = new TreeMap<>();
        for (Map.Entry<String, Object> entry : state.observed.entrySet()) {
            observed.put(entry.getKey(), new UnigramSyncClient.Entry(1, config.getString("device_id"), entry.getValue()));
        }
        byte[] baseline = UnigramSyncClient.encode(account, UnigramSettingsSync.Platform.ANDROID, observed);
        byte[] plaintext = null, box = null;
        FileOutputStream output = null;
        try {
            metadata.put("entries", UnigramSyncWire.b64(entries)).put("observed", UnigramSyncWire.b64(baseline)).put("counter", Long.toString(state.counter));
            plaintext = UnigramSyncWire.utf8(metadata.toString());
            byte[] digest = UnigramSyncCrypto.hash(plaintext);
            if (!Arrays.equals(digest, savedDigest)) {
                box = UnigramSyncWire.crypt(config, "local_key", 3, UnigramSyncWire.utf8(aad), plaintext, true);
                output = file.startWrite(); output.write(box); output.flush(); output.getFD().sync(); file.finishWrite(output); output = null;
                syncDirectory(file.getBaseFile().getParentFile());
                savedDigest = digest;
            }
        } finally {
            if (output != null) file.failWrite(output);
            Arrays.fill(entries, (byte)0); Arrays.fill(baseline, (byte)0);
            if (plaintext != null) Arrays.fill(plaintext, (byte)0);
            if (box != null) Arrays.fill(box, (byte)0);
        }
        if (resetLocalEdits) {
            new UnigramSyncCheckpoint(config, true, true).save();
            resetLocalEdits = false;
        }
    }
}
