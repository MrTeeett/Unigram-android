package org.unigram.android.settings;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.view.View;

import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;

public final class UnigramPresence {
    private UnigramPresence() {}

    public static int colorForStatus(int expires, int now, boolean localOnline,
            int onlineColor, boolean extended) {
        if (expires > now || expires <= 0 && localOnline) return onlineColor;
        if (!extended || expires <= 0) return 0;
        long elapsed = (long) now - expires;
        if (elapsed < 15 * 60) return Color.rgb(234, 234, 30);
        if (elapsed < 30 * 60) return Color.rgb(234, 132, 30);
        if (elapsed < 60 * 60) return Color.rgb(234, 30, 30);
        return 0;
    }

    public static int dialogColor(TLRPC.User user, int account, Theme.ResourcesProvider theme) {
        if (user == null || user.self || user.bot || MessagesController.isSupportUser(user)) return 0;
        MessagesController controller = MessagesController.getInstance(account);
        TLRPC.User current = controller.getUser(user.id);
        if (current != null) user = current;
        if (user.status == null) return 0;
        return colorForStatus(user.status.expires,
                ConnectionsManager.getInstance(account).getCurrentTime(),
                controller.onlinePrivacy.containsKey(user.id),
                Theme.getColor(Theme.key_chats_onlineCircle, theme),
                UnigramChatSettings.boolForDisplay("ShowOnlineStatus"));
    }

    public static int avatarColor(TLRPC.User user, int account, Theme.ResourcesProvider theme) {
        return UnigramChatSettings.boolForDisplay("ShowOnlineStatus") ? dialogColor(user, account, theme) : 0;
    }

    public static void installUpdates(View view) {
        class Refresh implements Runnable, View.OnAttachStateChangeListener,
                SharedPreferences.OnSharedPreferenceChangeListener {
            @Override
            public void run() {
                if (!view.isAttachedToWindow() || !UnigramChatSettings.boolForDisplay("ShowOnlineStatus")) return;
                if (view.isShown()) view.invalidate();
                view.postDelayed(this, 30_000);
            }

            @Override
            public void onViewAttachedToWindow(View attached) {
                view.removeCallbacks(this);
                UnigramChatSettings.addChangeListener(this);
                if (UnigramChatSettings.boolForDisplay("ShowOnlineStatus")) view.postDelayed(this, 30_000);
            }

            @Override
            public void onViewDetachedFromWindow(View detached) {
                view.removeCallbacks(this);
                UnigramChatSettings.removeChangeListener(this);
            }

            @Override
            public void onSharedPreferenceChanged(SharedPreferences preferences, String key) {
                if (key != null && !"ShowOnlineStatus".equals(key)) return;
                view.removeCallbacks(this);
                if (!view.isAttachedToWindow()) return;
                view.invalidate();
                if (UnigramChatSettings.boolForDisplay("ShowOnlineStatus")) view.postDelayed(this, 30_000);
            }
        }
        Refresh refresh = new Refresh();
        view.addOnAttachStateChangeListener(refresh);
        if (view.isAttachedToWindow()) refresh.onViewAttachedToWindow(view);
    }
}
