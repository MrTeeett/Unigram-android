package org.unigram.android.settings;

import android.graphics.drawable.Drawable;
import android.view.ViewGroup;

import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.ComposeDrawable;
import org.telegram.ui.Components.ChatAvatarContainer;

public final class UnigramChatTitle {
    private UnigramChatTitle() {
    }

    public static boolean centered(ChatActivity chat) {
        int mode = UnigramGeneralSettings.integerForDisplay("CenterActionBarTitleType");
        return mode != 0 && mode != 2 && chat != null
                && (!chat.isThreadChat() || chat.isTopic) && !chat.isReport()
                && chat.getChatMode() != ChatActivity.MODE_SEARCH
                && chat.getChatMode() != ChatActivity.MODE_SAVED;
    }

    public static ComposeDrawable composeDrawable(ChatActivity chat, Drawable background, Drawable icon) {
        return new ComposeDrawable(background, icon) {
            @Override
            public void setIconVisible(boolean visible, boolean animated) {
                super.setIconVisible(visible && !centered(chat), animated);
            }
        };
    }

    public static void bind(ChatActivity chat, ActionBarMenu menu, ChatAvatarContainer avatar,
                            ActionBarMenuItem header, ActionBarMenu.LazyItem attach) {
        boolean centered = centered(chat);
        menu.setCenteredTitle(centered && chat.getChatMode() != ChatActivity.MODE_QUICK_REPLIES);
        avatar.setAvatarOptionsMenuItem(header);
        if (header != null) {
            header.setForceHidden(centered);
        }
        if (attach != null) {
            attach.onView(view -> view.setForceHidden(centered));
        }
    }

    public static void updateMargins(ChatActivity chat, ChatAvatarContainer avatar) {
        if (centered(chat) && avatar != null
                && avatar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) avatar.getLayoutParams()).rightMargin = 0;
        }
    }
}
