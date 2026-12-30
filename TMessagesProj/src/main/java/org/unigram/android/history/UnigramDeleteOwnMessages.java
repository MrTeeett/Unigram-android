package org.unigram.android.history;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChatActivity;

import java.util.ArrayList;
import java.util.HashSet;

public final class UnigramDeleteOwnMessages {
    private final ChatActivity chat;
    private final long owner, originalDialog, mergedDialog;
    private final int cutoff, topic, epoch;
    private long dialog;
    private int offset, requestId, deleted;
    private boolean cancelled;
    private AlertDialog progress;

    private UnigramDeleteOwnMessages(ChatActivity chat) {
        this.chat = chat;
        epoch = UnigramMessageHistory.generation(chat.getCurrentAccount());
        owner = chat.getUserConfig().getClientUserId();
        originalDialog = chat.getDialogId();
        mergedDialog = chat.getMergeDialogId();
        dialog = originalDialog;
        topic = (int) chat.getTopicId();
        cutoff = chat.getConnectionsManager().getCurrentTime();
    }

    public static void confirm(ChatActivity chat) {
        if (chat.getParentActivity() == null || chat.isSecretChat() || chat.isInScheduleMode()
                || chat.getCurrentChat() == null || ChatObject.isChannelAndNotMegaGroup(chat.getCurrentChat())) return;
        chat.showDialog(new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                .setTitle(UnigramHistoryActivity.label("Удалить свои сообщения", "Delete my messages"))
                .setMessage(UnigramHistoryActivity.label("Удалить ваши сообщения в этом чате для всех участников? Сообщения от имени каналов не затрагиваются. Удаление нельзя отменить.",
                        "Delete your messages in this chat for everyone? Messages sent as channels are excluded. This cannot be undone."))
                .setPositiveButton(LocaleController.getString(R.string.Delete), (dialog, which) -> new UnigramDeleteOwnMessages(chat).start())
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
    }

    private void start() {
        progress = new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                .setTitle(UnigramHistoryActivity.label("Удаление своих сообщений", "Deleting my messages"))
                .setMessage(LocaleController.getString(R.string.Loading))
                .setNegativeButton(LocaleController.getString(R.string.Cancel), (dialog, which) -> cancel()).create();
        progress.setOnCancelListener(dialog -> cancel());
        progress.setOnDismissListener(dialog -> cancel());
        chat.showDialog(progress);
        search();
    }

    private boolean active() {
        return !cancelled && UnigramMessageHistory.active(chat.getCurrentAccount(), owner, epoch)
                && chat.getParentActivity() != null;
    }

    private void cancel() {
        cancelled = true;
        if (requestId != 0) chat.getConnectionsManager().cancelRequest(requestId, true);
    }

    private void search() {
        if (!active()) return;
        TLMethod_messages_search request = new TLMethod_messages_search();
        request.peer = chat.getMessagesController().getInputPeer(dialog);
        request.from_id = chat.getMessagesController().getInputPeer(owner);
        request.flags |= 1;
        if (dialog == originalDialog && topic != 0) {
            request.flags |= 2;
            request.top_msg_id = topic;
        }
        request.q = "";
        request.filter = new TLGen_MessagesFilter_inputMessagesFilterEmpty();
        request.limit = 100;
        request.offset_id = offset;
        request.max_date = cutoff;
        requestId = chat.getConnectionsManager().sendRequest(request, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            requestId = 0;
            if (!active()) return;
            if (error != null || !(response instanceof TLGen_messages_Messages)) {
                finish(false);
                return;
            }
            TLGen_messages_Messages result = (TLGen_messages_Messages) response;
            chat.getMessagesController().putUsers(result.users, false);
            chat.getMessagesController().putChats(result.chats, false);
            if (result.messages.isEmpty()) {
                if (dialog != mergedDialog && mergedDialog != 0) {
                    dialog = mergedDialog;
                    offset = 0;
                    search();
                } else finish(true);
                return;
            }
            int next = Integer.MAX_VALUE;
            ArrayList<Integer> ids = new ArrayList<>();
            HashSet<Integer> seen = new HashSet<>();
            for (TLRPC.Message message : result.messages) {
                next = Math.min(next, message.id);
                if (message.id > 0 && message.from_id != null && message.from_id.user_id == owner
                        && message.out && !message.post && message.date < cutoff
                        && org.telegram.messenger.MessageObject.getDialogId(message) == dialog
                        && org.telegram.messenger.MessageObject.canDeleteMessage(chat.getCurrentAccount(), false, message,
                                chat.getMessagesController().getChat(-dialog)) && seen.add(message.id)) ids.add(message.id);
            }
            if (next <= 0 || offset != 0 && next >= offset) {
                finish(false);
                return;
            }
            offset = next;
            if (ids.isEmpty()) search();
            else delete(ids);
        }));
    }

    private void delete(ArrayList<Integer> ids) {
        org.telegram.tgnet.TLMethod<?> request;
        TLGen_Chat peer = chat.getMessagesController().getChat(-dialog);
        boolean channel = ChatObject.isChannel(peer);
        if (channel) {
            TLMethod_channels_deleteMessages delete = new TLMethod_channels_deleteMessages();
            delete.channel = chat.getMessagesController().getInputChannel(-dialog);
            delete.id = ids;
            request = delete;
        } else {
            TLMethod_messages_deleteMessages delete = new TLMethod_messages_deleteMessages();
            delete.id = ids;
            delete.revoke = true;
            request = delete;
        }
        long peerId = dialog;
        requestId = chat.getConnectionsManager().sendRequest(request, (response, error) -> {
            if (!UnigramMessageHistory.active(chat.getCurrentAccount(), owner, epoch)) return;
            if (error == null && response instanceof TLGen_messages_AffectedMessages) {
                TLGen_messages_AffectedMessages result = (TLGen_messages_AffectedMessages) response;
                chat.getMessagesController().unigramApplyDeletionResult(peerId, result);
            }
            AndroidUtilities.runOnUIThread(() -> {
                requestId = 0;
                if (!UnigramMessageHistory.active(chat.getCurrentAccount(), owner, epoch)) return;
                if (error == null && response instanceof TLGen_messages_AffectedMessages) {
                    chat.getMessagesController().deleteMessages(ids, null, null, peerId,
                            peerId == originalDialog ? topic : 0, true, 0, true);
                    deleted += ids.size();
                }
                if (!active()) return;
                if (error != null || !(response instanceof TLGen_messages_AffectedMessages)) finish(false);
                else {
                    progress.setMessage(UnigramHistoryActivity.label("Удалено: ", "Deleted: ") + deleted);
                    search();
                }
            });
        });
    }

    private void finish(boolean success) {
        cancelled = true;
        progress.dismiss();
        if (chat.getParentActivity() == null) return;
        chat.showDialog(new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                .setTitle(UnigramHistoryActivity.label("Удалить свои сообщения", "Delete my messages"))
                .setMessage(UnigramHistoryActivity.label("Удалено: ", "Deleted: ") + deleted + (success ? ""
                        : UnigramHistoryActivity.label(". Удаление остановлено из-за ошибки сервера. Можно повторить позже.",
                                ". Deletion stopped after a server error. You can retry later.")))
                .setPositiveButton(LocaleController.getString(R.string.OK), null).create());
    }
}
