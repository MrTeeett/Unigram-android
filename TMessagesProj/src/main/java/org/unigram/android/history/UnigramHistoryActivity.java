package org.unigram.android.history;

import android.content.Context;
import android.os.Bundle;
import android.view.View;

import org.unigram.android.settings.UnigramChatSettings;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.PhotoViewer;

import java.util.ArrayList;

public final class UnigramHistoryActivity extends UniversalFragment {
    private final long dialogId, mergedDialogId, topicId;
    private final long owner;
    private final int kind, messageId, epoch;
    private final ArrayList<UnigramHistoryArchive.Entry> entries = new ArrayList<>();
    private boolean loading, hasMore = true, destroyed, failed;
    private int generation;
    private String query = "";

    public UnigramHistoryActivity(int account, long dialogId, long mergedDialogId, long topicId, int kind, int messageId) {
        currentAccount = account;
        epoch = UnigramMessageHistory.generation(account);
        owner = getUserConfig().getClientUserId();
        this.dialogId = dialogId;
        this.mergedDialogId = mergedDialogId;
        this.topicId = topicId;
        this.kind = kind;
        this.messageId = messageId;
    }

    public static String label(String ru, String en) {
        return UnigramChatSettings.russian() ? ru : en;
    }

    @Override
    protected CharSequence getTitle() {
        return kind == UnigramHistoryArchive.DELETED ? label("Удалённые сообщения", "Deleted messages")
                : kind == UnigramHistoryArchive.REVISION ? label("История изменений", "Edit history")
                : label("Закладки", "Bookmarks");
    }

    @Override
    public View createView(Context context) {
        View result = super.createView(context);
        load(false);
        return result;
    }

    @Override
    public void onFragmentDestroy() {
        destroyed = true;
        generation++;
        super.onFragmentDestroy();
    }

    private void load(boolean reset) {
        if (!UnigramMessageHistory.active(currentAccount, owner, epoch)) {
            entries.clear();
            finishFragment();
            return;
        }
        if (reset) {
            generation++;
            entries.clear();
            loading = false;
            hasMore = true;
        }
        if (loading || !hasMore || destroyed) return;
        loading = true;
        failed = false;
        int request = generation;
        refresh();
        UnigramMessageHistory.list(currentAccount, dialogId, mergedDialogId, topicId, kind,
                messageId, entries.size(), query, result -> {
            if (destroyed || request != generation || !UnigramMessageHistory.active(currentAccount, owner, epoch)) return;
            loading = false;
            failed = result == null;
            if (result != null) {
                entries.addAll(result);
                hasMore = result.size() == 50;
            }
            refresh();
        });
    }

    private void refresh() {
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asButton(-1, R.drawable.msg_search, query.isEmpty()
                ? label("Поиск в истории", "Search history") : query));
        items.add(UItem.asShadow(kind == UnigramHistoryArchive.BOOKMARK
                ? label("Закладки хранятся на этом устройстве.", "Bookmarks are stored on this device.")
                : label("Здесь доступны только сообщения, сохранённые этим устройством. Медиа доступны, пока они есть в кэше.",
                        "Only messages saved by this device are available. Media is available while cached.")));
        for (int i = 0; i < entries.size(); i++) {
            UnigramHistoryArchive.Entry entry = entries.get(i);
            org.telegram.tgnet.TLRPC.Message message = UnigramMessageHistory.deserialize(entry, owner);
            if (message == null) continue;
            items.add(UItem.asHeader(LocaleController.formatDateTime(message.date, false)
                    + " · " + label("Сохранено: ", "Saved: ") + LocaleController.formatDateTime(entry.savedAt, false)));
            MessageObject object = new MessageObject(currentAccount, message, true, true);
            object.forceAvatar = !object.isOutOwner();
            items.add(MessageFactory.of(i + 1, object, () -> showEntry(entry)));
        }
        if (failed) {
            items.add(UItem.asShadow(label("Не удалось прочитать зашифрованную историю. Повторите попытку или очистите её в настройках.",
                    "Encrypted history could not be read. Retry or reset it in settings.")));
            items.add(UItem.asButton(-2, label("Повторить", "Retry")));
        } else if (loading) {
            items.add(UItem.asShadow(LocaleController.getString(R.string.Loading)));
        } else if (entries.isEmpty()) {
            items.add(UItem.asShadow(label("Сохранённых сообщений нет", "No saved messages")));
        } else if (hasMore) {
            items.add(UItem.asButton(-2, label("Загрузить ещё", "Load more")));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == -2) {
            load(false);
        } else if (item.id == -1) {
            EditTextBoldCursor input = new EditTextBoldCursor(getParentActivity());
            input.setSingleLine(true);
            input.setText(query);
            input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
            input.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), AndroidUtilities.dp(8));
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(label("Поиск в истории", "Search history")).setView(input)
                    .setPositiveButton(LocaleController.getString(R.string.Search), (dialog, which) -> {
                        query = input.getText().toString();
                        load(true);
                    }).setNeutralButton(label("Сбросить", "Reset"), (dialog, which) -> {
                        query = "";
                        load(true);
                    }).setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
        } else if (item.id > 0 && item.id <= entries.size()) {
            showEntry(entries.get(item.id - 1));
        }
    }

    private void showEntry(UnigramHistoryArchive.Entry entry) {
        if (!UnigramMessageHistory.active(currentAccount, owner, epoch)) return;
        org.telegram.tgnet.TLRPC.Message message = UnigramMessageHistory.deserialize(entry, owner);
        if (message == null) return;
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(getTitle()).setMessage(message.message)
                .setItems(new CharSequence[]{LocaleController.getString(R.string.Copy),
                        label("Открыть чат", "Open chat"), label("Просмотреть медиа", "View media"),
                        label("Удалить из локального хранилища", "Remove from local storage")}, (dialog, which) -> {
                    if (which == 0) {
                        AndroidUtilities.addToClipboard(message.message);
                    } else if (which == 1) {
                        Bundle args = new Bundle();
                        if (entry.dialogId > 0) args.putLong("user_id", entry.dialogId);
                        else args.putLong("chat_id", -entry.dialogId);
                        if (kind == UnigramHistoryArchive.BOOKMARK) args.putInt("message_id", entry.messageId);
                        ChatActivity target = null;
                        if (entry.dialogId < 0 && entry.topicId != 0) {
                            org.telegram.tgnet.TLRPC.TL_forumTopic topic = getMessagesController().getTopicsController()
                                    .findTopic(-entry.dialogId, entry.topicId);
                            target = org.telegram.ui.Components.Forum.ForumUtilities.getChatActivityForTopic(this,
                                    -entry.dialogId, topic, kind == UnigramHistoryArchive.BOOKMARK ? entry.messageId : 0, args);
                        }
                        if (target == null) target = new ChatActivity(args);
                        target.setCurrentAccount(currentAccount);
                        presentFragment(target);
                    } else if (which == 2) {
                        MessageObject object = new MessageObject(currentAccount, message, true, true);
                        object.checkMediaExistance();
                        if ((object.isPhoto() || object.isVideo() || object.isGif())
                                && (object.mediaExists || object.attachPathExists)) {
                            message.noforwards = true;
                            PhotoViewer.getInstance().setParentActivity(this);
                            ArrayList<MessageObject> media = new ArrayList<>();
                            media.add(object);
                            PhotoViewer.getInstance().openPhoto(media, 0, 0, 0, 0, new PhotoViewer.EmptyPhotoViewerProvider());
                        } else {
                            BulletinFactory.of(this).createSimpleBulletin(R.drawable.msg_info,
                                    label("Медиа недоступно в локальном кэше", "Media is unavailable in the local cache")).show();
                        }
                    } else {
                        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                                .setTitle(label("Удалить локальную копию?", "Remove local copy?"))
                                .setMessage(label("Удалить эту запись из хранилища на этом устройстве?", "Remove this record from storage on this device?"))
                                .setPositiveButton(LocaleController.getString(R.string.Delete), (d, w) -> {
                                    if (!UnigramMessageHistory.active(currentAccount, owner, epoch)) return;
                                    UnigramMessageHistory.remove(currentAccount, entry, success -> {
                                        if (destroyed) return;
                                        if (success) { entries.remove(entry); refresh(); }
                                        else BulletinFactory.of(this).createSimpleBulletin(R.drawable.msg_info,
                                                label("Не удалось удалить запись", "Could not remove the record")).show();
                                    });
                                }).setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
                    }
                }).setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        onClick(item, view, position, x, y);
        return true;
    }

    public static final class MessageFactory extends UItem.UItemFactory<ChatMessageCell> {
        static { setup(new MessageFactory()); }

        @Override
        public ChatMessageCell createView(Context context, RecyclerListView list, int account,
                int classGuid, Theme.ResourcesProvider resources) {
            ChatMessageCell cell = new ChatMessageCell(context, account);
            cell.setDelegate(new ChatMessageCell.ChatMessageCellDelegate() {
                @Override public boolean canPerformActions() { return false; }
            });
            return cell;
        }

        @Override
        public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter, UniversalRecyclerView list) {
            ((ChatMessageCell) view).setMessageObject((MessageObject) item.object, null, false, false, false);
            Runnable actions = (Runnable) item.object2;
            view.setOnClickListener(v -> actions.run());
            view.setOnLongClickListener(v -> { actions.run(); return true; });
        }

        static UItem of(int id, MessageObject object, Runnable actions) {
            UItem item = UItem.ofFactory(MessageFactory.class);
            item.id = id;
            item.object = object;
            item.object2 = actions;
            return item;
        }
    }
}
