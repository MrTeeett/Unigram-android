package org.unigram.android.settings;

import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChannelAdminLogActivity;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.ChatUsersActivity;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.StatisticActivity;

public final class UnigramChatHeader {
    private static final int ADMIN = 7200, LOG = 7201, STATS = 7202, PERMISSIONS = 7203,
            MEMBERS = 7204, LINKED = 7205, BEGINNING = 7206, MESSAGE = 7207;
    public static final int HIDE_TITLE = 7208;
    private static final int VIEW_DELETED = 7209, CLEAR_DELETED = 7210, DELETE_OWN = 7211, BOOKMARKS = 7212;

    private UnigramChatHeader() {}

    public static void fill(ChatActivity chat, ActionBarMenuItem menu) {
        TLRPC.Chat current = chat.getCurrentChat();
        TLRPC.ChatFull info = chat.getCurrentChatInfo();
        if (current != null) {
            add(menu, "ChannelAdministrators", ADMIN, R.drawable.msg_admins);
            add(menu, "EventLog", LOG, R.drawable.msg_log);
            add(menu, "Statistics", STATS, R.drawable.msg_stats);
            add(menu, "ChannelPermissions", PERMISSIONS, R.drawable.msg_permissions);
            add(menu, "GroupMembers", MEMBERS, R.drawable.msg_groups);
        }
        if (current != null) add(menu, "ChatMenuItemLinkedChat", LINKED, R.drawable.msg_discussion);
        if (!chat.isSecretChat() && !chat.isInScheduleMode()) {
            add(menu, "ChatMenuItemToBeginning", BEGINNING, R.drawable.msg_go_up);
            add(menu, "ChatMenuItemGoToMessage", MESSAGE, R.drawable.msg_search);
        }
        add(menu, "ChatMenuItemHideTitle", HIDE_TITLE, R.drawable.msg_stories_myhide);
        if (!chat.isSecretChat() && !chat.isInScheduleMode()) {
            add(menu, "ChatMenuItemViewDeleted", VIEW_DELETED, R.drawable.msg_view_file);
            add(menu, "ChatMenuItemClearDeleted", CLEAR_DELETED, R.drawable.msg_clear);
            if (current != null && !ChatObject.isChannelAndNotMegaGroup(current)) {
                add(menu, "ChatMenuItemDeleteOwnMessages", DELETE_OWN, R.drawable.msg_delete);
            }
            if (UnigramChatSettings.bool("ShowAddToBookmark")) menu.lazilyAddSubItem(BOOKMARKS,
                    R.drawable.msg_saved, org.unigram.android.history.UnigramHistoryActivity.label("Закладки", "Bookmarks"));
        }
        update(chat, menu);
    }

    public static void update(ChatActivity chat, ActionBarMenuItem menu) {
        TLRPC.Chat current = chat.getCurrentChat();
        TLRPC.ChatFull info = chat.getCurrentChatInfo();
        boolean admin = ChatObject.hasAdminRights(current);
        menu.setSubItemShown(ADMIN, admin);
        menu.setSubItemShown(PERMISSIONS, admin);
        menu.setSubItemShown(MEMBERS, admin);
        menu.setSubItemShown(LOG, admin && ChatObject.isChannel(current));
        menu.setSubItemShown(STATS, admin && info != null && info.can_view_stats);
        menu.setSubItemShown(LINKED, info != null && info.linked_chat_id != 0);
    }

    private static void add(ActionBarMenuItem menu, String key, int id, int icon) {
        if (UnigramChatSettings.bool(key)) menu.lazilyAddSubItem(id, icon,
                UnigramChatSettings.localized(UnigramChatSettings.metadata(key).optJSONObject("title")));
    }

    public static boolean handle(ChatActivity chat, int id, Runnable hideTitle) {
        if (id >= VIEW_DELETED && id <= BOOKMARKS) {
            if (id == DELETE_OWN) org.unigram.android.history.UnigramDeleteOwnMessages.confirm(chat);
            else if (id == CLEAR_DELETED) {
                chat.showDialog(new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                        .setTitle(org.unigram.android.history.UnigramHistoryActivity.label("Очистить историю", "Clear history"))
                        .setMessage(org.unigram.android.history.UnigramHistoryActivity.label(
                                "Очистить локальную историю удалений и правок этого чата? Закладки сохранятся.",
                                "Clear this chat's local deletion and edit history? Bookmarks will be kept."))
                        .setPositiveButton(LocaleController.getString(R.string.Clear), (dialog, which) ->
                                org.unigram.android.history.UnigramMessageHistory.clearDeleted(chat.getCurrentAccount(),
                                        chat.getDialogId(), chat.getMergeDialogId(), success -> {
                                    if (chat.getParentActivity() != null) org.telegram.ui.Components.BulletinFactory.of(chat)
                                            .createSimpleBulletin(success ? R.raw.contact_check : R.raw.error,
                                                    org.unigram.android.history.UnigramHistoryActivity.label(success ? "История очищена" : "Не удалось очистить историю",
                                                            success ? "History cleared" : "History could not be cleared")).show();
                                }))
                        .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
            } else chat.presentFragment(new org.unigram.android.history.UnigramHistoryActivity(chat.getCurrentAccount(),
                    chat.getDialogId(), chat.getMergeDialogId(), chat.getTopicId(),
                    id == VIEW_DELETED ? org.unigram.android.history.UnigramHistoryArchive.DELETED
                            : org.unigram.android.history.UnigramHistoryArchive.BOOKMARK, 0));
            return true;
        }
        if (id < ADMIN || id > HIDE_TITLE) return false;
        TLRPC.Chat current = chat.getCurrentChat();
        TLRPC.ChatFull info = chat.getCurrentChatInfo();
        if (id <= MEMBERS) {
            if (!ChatObject.hasAdminRights(current)) return true;
            if (id == LOG) {
                if (ChatObject.isChannel(current)) chat.presentFragment(new ChannelAdminLogActivity(current));
            } else if (id == STATS) {
                if (info != null && info.can_view_stats) chat.presentFragment(StatisticActivity.create(current, false));
            } else {
                Bundle args = new Bundle();
                args.putLong("chat_id", current.id);
                args.putInt("type", id == PERMISSIONS ? ChatUsersActivity.TYPE_KICKED
                        : id == MEMBERS ? ChatUsersActivity.TYPE_USERS : ChatUsersActivity.TYPE_ADMIN);
                ChatUsersActivity fragment = new ChatUsersActivity(args);
                fragment.setInfo(info);
                chat.presentFragment(fragment);
            }
        } else if (id == LINKED) {
            if (info == null || info.linked_chat_id == 0) return true;
            Bundle args = new Bundle();
            args.putLong("chat_id", info.linked_chat_id);
            if (chat.getMessagesController().checkCanOpenChat(args, chat)) chat.presentFragment(new ChatActivity(args));
        } else if (id == BEGINNING) {
            chat.scrollToMessageId(1, 0, false, 0, true, 0);
        } else if (id == MESSAGE) {
            goToMessage(chat);
        } else {
            hideTitle.run();
        }
        return true;
    }

    private static void goToMessage(ChatActivity chat) {
        if (chat.getParentActivity() == null) return;
        EditTextBoldCursor input = new EditTextBoldCursor(chat.getParentActivity());
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setGravity(Gravity.START);
        input.setTextSize(18);
        input.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), AndroidUtilities.dp(8));
        input.setHint(UnigramChatSettings.russian() ? "Номер сообщения" : "Message ID");
        AlertDialog dialog = new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                .setTitle(UnigramChatSettings.localized(UnigramChatSettings.metadata("ChatMenuItemGoToMessage").optJSONObject("title")))
                .setView(input)
                .setPositiveButton(LocaleController.getString(R.string.OK), null)
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create();
        chat.showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int messageId = Integer.parseInt(input.getText().toString());
                if (messageId <= 0) throw new NumberFormatException();
                dialog.dismiss();
                chat.scrollToMessageId(messageId, 0, false, 0, true, 0);
            } catch (NumberFormatException ignored) {
                input.setError(UnigramChatSettings.russian() ? "Введите положительный номер" : "Enter a positive message ID");
            }
        });
    }
}
