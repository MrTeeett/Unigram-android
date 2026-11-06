package org.unigram.android.settings;

import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONObject;
import org.unigram.shared.contracts.UnigramSettingsFile;

public final class UnigramSyncRecoveryTest {
    private static void check(boolean value, String name) { if (!value) throw new AssertionError(name); }
    private interface Checked { void run() throws Exception; }
    private static void reject(Checked action, String name) throws Exception {
        try { action.run(); } catch (Exception expected) { return; }
        throw new AssertionError(name);
    }
    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        JSONObject fixture = new JSONObject(Files.readString(Path.of(args[1])));
        UnigramSettingsFile.Account account = new UnigramSettingsFile.Account(123456, false);
        JSONObject config = fixture.getJSONObject("config"), remote = fixture.getJSONObject("remote");
        UnigramSyncRecovery.Enrollment enrollment = UnigramSyncRecovery.enroll(null, account, remote);
        check(enrollment.config.getString("root_key").equals(config.getString("root_key"))
                && enrollment.config.getString("owner_seed").equals(config.getString("owner_seed"))
                && enrollment.config.getString("profile_id").equals(config.getString("profile_id"))
                && !enrollment.config.getString("device_id").equals(config.getString("device_id")), "Android restores Qt's encrypted group copy with a fresh identity");
        var writers = UnigramSyncWire.verifyControl(enrollment.config, enrollment.request.getJSONObject("control"), 2);
        check(writers.size() == 2, "the old device remains enrolled");
        var entries = UnigramSyncWire.open(enrollment.config, fixture.getJSONObject("envelope"), fixture.getJSONObject("head"), writers);
        check(entries.size() == 1, "Android decrypts settings published by Qt using recovered keys");
        JSONObject committed = new JSONObject(remote.toString()).put("state", new JSONObject()
                .put("control", enrollment.request.getJSONObject("control")).put("revision", "2"));
        UnigramSyncRecovery.Enrollment retried = UnigramSyncRecovery.enroll(enrollment.config, account, committed);
        check(retried.request.getString("token").equals(enrollment.request.getString("token"))
                && retried.request.getJSONObject("control").getString("operation_id").equals(enrollment.request.getJSONObject("control").getString("operation_id")), "retry preserves device credentials");
        reject(() -> UnigramSyncRecovery.enroll(null, new UnigramSettingsFile.Account(123457, false), remote), "different Telegram account accepted");
        reject(() -> UnigramSyncRecovery.enroll(null, new UnigramSettingsFile.Account(123456, true), remote), "test account accepted production copy");
        JSONObject damaged = new JSONObject(remote.toString());
        JSONObject copy = damaged.getJSONObject("backup");
        byte[] box = UnigramSyncWire.unb64(copy.getString("box")); box[0] ^= 1;
        copy.put("box", UnigramSyncWire.b64(box));
        reject(() -> UnigramSyncRecovery.enroll(null, account, damaged), "damaged recovery box accepted");
        JSONObject backup = UnigramSyncRecovery.backup(config, account, remote);
        JSONObject own = new JSONObject(remote.toString()).put("backup", backup.getJSONObject("backup"));
        check(UnigramSyncRecovery.enroll(null, account, own).config.getString("root_key").equals(config.getString("root_key")), "Android encrypts a recoverable copy using the same wire format");
        System.out.println("sync recovery: Qt/Android key and settings interoperability, account isolation, tamper and retries passed");
    }
}
