package org.unigram.android.settings;

import org.unigram.android.security.UnigramDeviceProfile;
import org.unigram.shared.contracts.UnigramQuickReply;
import org.unigram.shared.contracts.UnigramSettingsFile;
import java.io.IOException;

public final class UnigramQuickReplies {
    private UnigramQuickReplies() {}

    static String key(UnigramSettingsFile.Account account, String key) throws IOException {
        if (UnigramQuickReply.slot(key) < 1) throw new IOException("Invalid quick reply slot");
        return UnigramPremiumSettings.key(account) + "." + key;
    }

    static String state(UnigramSettingsFile.Account account, String key) throws IOException {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            try { return UnigramQuickReply.parse(UnigramPremiumSettings.preferences().getString(key(account, key), "")).serialize(); }
            catch (IllegalArgumentException invalid) { throw new IOException("Invalid quick reply", invalid); }
        }
    }

    public static UnigramQuickReply.Reply get(int account, int slot) {
        try { return UnigramQuickReply.parse(state(UnigramSettingsTransfer.account(account), UnigramQuickReply.key(slot))); }
        catch (IOException | RuntimeException invalid) { return UnigramQuickReply.parse(""); }
    }

    public static boolean set(int account, int slot, UnigramQuickReply.Reply reply) {
        try {
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                UnigramDeviceProfile.requireReady();
                UnigramSettingsFile.Account scope = UnigramSettingsTransfer.account(account);
                String key = key(scope, UnigramQuickReply.key(slot));
                String value = UnigramQuickReply.parse(reply.serialize()).serialize();
                String previous = UnigramPremiumSettings.preferences().getString(key, "");
                if (previous.equals(value)) return true;
                if (!UnigramPremiumSettings.preferences().edit().putString(key, value).commit()) return false;
                if (!UnigramServerSync.accountFieldChanged(account, scope, UnigramQuickReply.field(slot))) {
                    UnigramPremiumSettings.preferences().edit().putString(key, previous).commit();
                    return false;
                }
                UnigramPremiumSettings.applied(scope);
                return true;
            }
        } catch (IOException | RuntimeException invalid) { return false; }
    }
}
