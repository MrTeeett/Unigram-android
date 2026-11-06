package org.unigram.android.settings;

import android.content.Context;
import android.view.ViewGroup;

import org.telegram.messenger.NotificationCenter;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.ChatAvatarContainer;

public class UnigramChatAvatarContainer extends ChatAvatarContainer implements NotificationCenter.NotificationCenterDelegate {
    public UnigramChatAvatarContainer(Context context, ChatActivity chat, boolean secret,
                                 Theme.ResourcesProvider resourcesProvider) {
        super(context, chat, secret, resourcesProvider);
    }

    @Override
    protected boolean isCentered() {
        return UnigramChatTitle.centered(getChatActivity());
    }

    @Override
    protected boolean isPreviewMode() {
        ChatActivity chat = getChatActivity();
        return chat != null && chat.isInPreviewMode();
    }

    @Override
    public void setLayoutParams(ViewGroup.LayoutParams params) {
        if (isCentered() && params instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) params).rightMargin = 0;
        }
        super.setLayoutParams(params);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        NotificationCenter.getInstance(getChatActivity().getCurrentAccount())
                .addObserver(this, NotificationCenter.dialogsUnreadCounterChanged);
    }

    @Override
    protected void onDetachedFromWindow() {
        NotificationCenter.getInstance(getChatActivity().getCurrentAccount())
                .removeObserver(this, NotificationCenter.dialogsUnreadCounterChanged);
        super.onDetachedFromWindow();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.dialogsUnreadCounterChanged) {
            getChatActivity().getActionBar().invalidate();
        } else {
            super.didReceivedNotification(id, account, args);
        }
    }
}
