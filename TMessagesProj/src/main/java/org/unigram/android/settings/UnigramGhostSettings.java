package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;
import org.unigram.android.security.UnigramDeviceProfile;
import org.unigram.shared.contracts.UnigramGhostMode;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import java.io.IOException;

public final class UnigramGhostSettings {
    public static final String PREFERENCES = "nx-ghost-v1";
    private UnigramGhostSettings() {}

    public static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
    static String key(UnigramSettingsFile.Account account) throws IOException {
        if (account == null || account.userId <= 0) throw new IOException("No ghost account");
        return "state." + UnigramSyncWire.accountScope(account);
    }
    public static String state(UnigramSettingsFile.Account account) throws IOException {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            try {
                String value = preferences().getString(key(account), "");
                return UnigramGhostMode.parse(value).serialize();
            } catch (IllegalArgumentException malformed) { throw new IOException("Invalid ghost state", malformed); }
        }
    }
    public static UnigramGhostMode.Config get(int slot) {
        if (ApplicationLoader.applicationContext == null || !UserConfig.getInstance(slot).isClientActivated()) return UnigramGhostMode.Config.defaults();
        try { return UnigramGhostMode.parse(state(UnigramSettingsTransfer.account(slot))); }
        catch (IOException | RuntimeException unavailable) { return UnigramGhostMode.Config.hidden().readAfterSend(false); }
    }
    public static boolean set(int slot, UnigramGhostMode.Config config) {
        try {
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                UnigramDeviceProfile.requireReady();
                UnigramSettingsFile.Account account = UnigramSettingsTransfer.account(slot);
                String previous = preferences().getString(key(account), "");
                String value = config.serialize();
                if (value.equals(previous)) return true;
                boolean wasHidden = get(slot).hides(UnigramGhostMode.ONLINE);
                if (!preferences().edit().putString(key(account), value).commit()) return false;
                if (!UnigramServerSync.ghostChanged(slot, account)) {
                    preferences().edit().putString(key(account), previous).commit();
                    return false;
                }
                if (wasHidden != config.hides(UnigramGhostMode.ONLINE)) UnigramGhostRequests.updatePresence(slot, account);
                changed(account);
                return true;
            }
        } catch (IOException | RuntimeException unavailable) { return false; }
    }
    static void applied(UnigramSettingsFile.Account account) {
        if (account == null) return;
        changed(account);
        for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
            if (!UserConfig.getInstance(slot).isClientActivated()) continue;
            try {
                if (account.matches(UnigramSettingsTransfer.account(slot))) UnigramGhostRequests.updatePresence(slot, account);
            } catch (IOException unavailable) { }
        }
    }
    private static void changed(UnigramSettingsFile.Account account) {
        AndroidUtilities.runOnUIThread(() -> {
            for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
                if (!UserConfig.getInstance(slot).isClientActivated()) continue;
                try {
                    if (account.matches(UnigramSettingsTransfer.account(slot))) {
                        NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.mainUserInfoChanged);
                    }
                } catch (IOException unavailable) { }
            }
        });
    }
    public static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
    public static String title() { return label("Режим призрака", "Ghost mode"); }
    public static String status(UnigramGhostMode.Config config) {
        return config.active() ? label("Включён", "On") : config.mask != 0
                ? label("Настроен частично", "Partially enabled") : label("Выключен", "Off");
    }
    public static String display(String value) {
        try {
            UnigramGhostMode.Config config = UnigramGhostMode.parse(value);
            return status(config) + label(" · исключений: ", " · exceptions: ") + config.exceptions.size();
        } catch (IllegalArgumentException malformed) { return label("Некорректные настройки", "Invalid settings"); }
    }
}
