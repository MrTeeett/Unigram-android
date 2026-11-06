package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;

final class UnigramCloudSyncSettings {
    enum Backend { BOT, SERVER }
    interface Callback { void complete(boolean success); }

    private UnigramCloudSyncSettings() { }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("nx-cloud-sync-v1", Context.MODE_PRIVATE);
    }

    private static String scope(int account) throws Exception {
        return UnigramSyncWire.accountScope(UnigramSettingsTransfer.account(account));
    }

    static Backend backend(int account) {
        try { return preferences().getBoolean("server_" + scope(account), false) ? Backend.SERVER : Backend.BOT; }
        catch (Exception unavailable) { return Backend.BOT; }
    }

    static String backendTitle(int account) {
        return backend(account) == Backend.SERVER
                ? label("Свой сервер", "Own server") : label("Бот Telegram", "Telegram bot");
    }

    static void select(int account, Backend backend, Callback callback) {
        final String expectedScope;
        try { expectedScope = scope(account); }
        catch (Exception unavailable) { callback.complete(false); return; }
        Runnable save = () -> {
            boolean saved;
            try {
                saved = expectedScope.equals(scope(account)) && preferences().edit()
                        .putBoolean("server_" + expectedScope, backend == Backend.SERVER).commit();
            } catch (Exception unavailable) { saved = false; }
            if (saved) { UnigramServerSync.policyChanged(); UnigramSyncJobService.update(); }
            callback.complete(saved);
        };
        if (backend == Backend.BOT) {
            UnigramServerSync.setHistoryEnabled(account, false, history -> {
                if (!"history_paused".equals(history.message)) { callback.complete(false); return; }
                if (!UnigramServerSync.enabled(account)) { save.run(); return; }
                UnigramServerSync.setEnabled(account, false, result -> {
                    if ("paused".equals(result.message)) save.run();
                    else callback.complete(false);
                });
            });
        } else {
            if (!UnigramBotSync.enabled(account) && !UnigramBotSync.receiveEnabled(account)) { save.run(); return; }
            UnigramBotSync.setEnabled(account, false, (stage, current, total) -> { }, result -> {
                if (!"automatic_off".equals(result.message)) { callback.complete(false); return; }
                UnigramBotSync.setReceiveEnabled(account, false, (stage, current, total) -> { }, received -> {
                    if ("receive_off".equals(received.message)) save.run();
                    else callback.complete(false);
                });
            });
        }
    }

    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
}
