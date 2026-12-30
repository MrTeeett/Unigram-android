package org.unigram.android.settings;

import org.telegram.messenger.ChatObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.ChatRightsEditActivity;

public final class UnigramChatModeration {
    public static final int ADMIN = 7120, PERMISSIONS = 7121;
    private UnigramChatModeration() {}

    private static TLRPC.ChatParticipant participant(MessageObject message) {
        TLGen_ChatFull info = MessagesController.getInstance(message.currentAccount).getChatFull(-message.getDialogId());
        if (info == null || info.participants == null) return null;
        for (TLRPC.ChatParticipant p : info.participants.participants) {
            if (p.user_id == message.getFromChatId()) return p;
        }
        return null;
    }

    public static boolean allowed(MessageObject message, boolean admin) {
        if (message == null || message.getDialogId() >= 0 || message.getFromChatId() <= 0
                || message.getFromChatId() == UserConfig.getInstance(message.currentAccount).getClientUserId()) return false;
        TLGen_Chat chat = MessagesController.getInstance(message.currentAccount).getChat(-message.getDialogId());
        TLRPC.ChatParticipant p = participant(message);
        if (chat == null || p == null) return false;
        if (!ChatObject.isChannel(chat)) return chat.creator && !(p instanceof TLRPC.TL_chatParticipantCreator);
        if (!(p instanceof TLRPC.TL_chatChannelParticipant)) return false;
        TLRPC.ChannelParticipant channel = ((TLRPC.TL_chatChannelParticipant) p).channelParticipant;
        if (channel instanceof TLRPC.TL_channelParticipantCreator
                || channel instanceof TLRPC.TL_channelParticipantAdmin && !channel.can_edit) return false;
        return admin ? ChatObject.canAddAdmins(chat) : ChatObject.canBlockUsers(chat);
    }

    public static void open(ChatActivity fragment, MessageObject message, boolean admin) {
        if (!allowed(message, admin) || fragment.getParentActivity() == null) return;
        TLGen_Chat chat = fragment.getCurrentChat();
        TLRPC.ChatParticipant p = participant(message);
        if (chat == null || chat.id != -message.getDialogId() || p == null) return;
        TLRPC.ChannelParticipant channel = p instanceof TLRPC.TL_chatChannelParticipant
                ? ((TLRPC.TL_chatChannelParticipant) p).channelParticipant : null;
        Runnable open = () -> {
            if (!allowed(message, admin) || fragment.getParentActivity() == null) return;
            fragment.presentFragment(new ChatRightsEditActivity(message.getFromChatId(), chat.id,
                    channel == null ? null : channel.admin_rights, chat.default_banned_rights,
                    channel == null ? null : channel.banned_rights, channel == null ? "" : channel.rank,
                    admin ? ChatRightsEditActivity.TYPE_ADMIN : ChatRightsEditActivity.TYPE_BANNED,
                    true, false, null));
        };
        if (!admin && (channel instanceof TLRPC.TL_channelParticipantAdmin || p instanceof TLRPC.TL_chatParticipantAdmin)) {
            fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity(), fragment.getResourceProvider())
                    .setTitle(LocaleController.getString(R.string.ChangePermissions))
                    .setMessage(UnigramChatSettings.russian() ? "Администратор будет снят с должности. Продолжить?" : "This administrator will be demoted. Continue?")
                    .setPositiveButton(LocaleController.getString(R.string.OK), (d, which) -> open.run())
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
        } else open.run();
    }
}
