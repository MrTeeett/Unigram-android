package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;
import org.unigram.android.security.UnigramDeviceProfile;
import org.unigram.shared.contracts.UnigramLocalPremium;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class UnigramPremiumSettings {
    public static final String PREFERENCES = "nx-premium-v1";
    private static final ConcurrentHashMap<String, UnigramLocalPremium.Config> CACHE = new ConcurrentHashMap<>();
    private static final UnigramLocalPremium.Config DEFAULT = UnigramLocalPremium.Config.defaults();
    private static final Map<TLRPC.User, Binding> USERS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final class Binding {
        final int slot;
        final UnigramSettingsFile.Account account;
        Binding(int slot, UnigramSettingsFile.Account account) { this.slot = slot; this.account = account; }
    }
    private UnigramPremiumSettings() {}
    public static void bind(int slot, TLRPC.User user) {
        if (user == null || user.id != UserConfig.getInstance(slot).getClientUserId()) return;
        try { USERS.put(user, new Binding(slot, UnigramSettingsTransfer.account(slot))); }
        catch (IOException unavailable) { }
    }

    public static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
    static String key(UnigramSettingsFile.Account account) throws IOException {
        if (account == null || account.userId <= 0) throw new IOException("No Premium account");
        return "state." + UnigramSyncWire.accountScope(account);
    }
    private static String cacheKey(UnigramSettingsFile.Account account) { return account.userId + ":" + account.test; }
    public static String state(UnigramSettingsFile.Account account) throws IOException {
        synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
            try { return UnigramLocalPremium.parse(preferences().getString(key(account), "")).serialize(); }
            catch (IllegalArgumentException malformed) { throw new IOException("Invalid Premium state", malformed); }
        }
    }
    public static UnigramLocalPremium.Config get(int slot) {
        if (slot < 0 || slot >= UserConfig.MAX_ACCOUNT_COUNT || ApplicationLoader.applicationContext == null || !UserConfig.getInstance(slot).isClientActivated()) return DEFAULT;
        try {
            UnigramSettingsFile.Account account = UnigramSettingsTransfer.account(slot);
            String scope = cacheKey(account);
            UnigramLocalPremium.Config cached = CACHE.get(scope);
            if (cached != null) return cached;
            UnigramLocalPremium.Config value = UnigramLocalPremium.parse(state(account));
            CACHE.put(scope, value);
            long remaining = value.until * 1000L - System.currentTimeMillis();
            if (value.enabled && value.emojiId != 0 && remaining > 0) {
                AndroidUtilities.runOnUIThread(() -> {
                    UnigramLocalPremium.Config current = CACHE.get(scope);
                    if (current != null && current.emojiId == value.emojiId && current.until == value.until) applied(account);
                }, remaining);
            }
            return value;
        } catch (IOException | RuntimeException unavailable) { return DEFAULT; }
    }
    public static UnigramLocalPremium.Config forUser(TLRPC.User user) {
        if (user == null) return DEFAULT;
        Binding binding = USERS.get(user);
        if (binding != null) {
            try { if (binding.account.matches(UnigramSettingsTransfer.account(binding.slot))) return get(binding.slot); }
            catch (IOException unavailable) { }
        }
        if (user.self) {
            for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
                if (UserConfig.getInstance(slot).getCurrentUser() == user) return get(slot);
            }
        }
        return DEFAULT;
    }
    public static boolean badge(int slot, TLRPC.User user) {
        if (user == null || user.id != UserConfig.getInstance(slot).getClientUserId()) return false;
        UnigramLocalPremium.Config local = get(slot);
        return local.has(UnigramLocalPremium.BADGE) || local.status(System.currentTimeMillis() / 1000) != 0;
    }
    public static boolean set(int slot, UnigramLocalPremium.Config config) {
        try {
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                UnigramDeviceProfile.requireReady();
                UnigramSettingsFile.Account account = UnigramSettingsTransfer.account(slot);
                String scope = key(account), value = config.serialize();
                String previous = preferences().getString(scope, "");
                if (previous.equals(value)) return true;
                if (!preferences().edit().putString(scope, value).commit()) return false;
                CACHE.remove(cacheKey(account));
                if (!UnigramServerSync.accountFieldChanged(slot, account, UnigramLocalPremium.FIELD_ID)) {
                    preferences().edit().putString(scope, previous).commit();
                    CACHE.remove(cacheKey(account));
                    return false;
                }
                applied(account);
                return true;
            }
        } catch (IOException | RuntimeException unavailable) { return false; }
    }
    static void applied(UnigramSettingsFile.Account account) {
        if (account == null) return;
        CACHE.remove(cacheKey(account));
        AndroidUtilities.runOnUIThread(() -> {
            for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
                if (!UserConfig.getInstance(slot).isClientActivated()) continue;
                try {
                    if (!account.matches(UnigramSettingsTransfer.account(slot))) continue;
                    UnigramChatFolders.invalidate(slot);
                    UnigramChatFolders.install(slot, false);
                    NotificationCenter center = NotificationCenter.getInstance(slot);
                    center.postNotificationName(NotificationCenter.mainUserInfoChanged);
                    center.postNotificationName(NotificationCenter.userEmojiStatusUpdated, UserConfig.getInstance(slot).getCurrentUser());
                    center.postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_ALL | MessagesController.UPDATE_MASK_EMOJI_STATUS);
                    center.postNotificationName(NotificationCenter.dialogsNeedReload);
                } catch (IOException unavailable) { }
            }
        });
    }
    public static String title() { return UnigramGhostSettings.label("Премиум", "Premium"); }
    public static String display(String value) {
        try { return UnigramLocalPremium.parse(value).enabled ? UnigramGhostSettings.label("Локальный Premium включён", "Local Premium enabled") : UnigramGhostSettings.label("Локальный Premium выключен", "Local Premium disabled"); }
        catch (IllegalArgumentException malformed) { return UnigramGhostSettings.label("Некорректные настройки", "Invalid settings"); }
    }
}
