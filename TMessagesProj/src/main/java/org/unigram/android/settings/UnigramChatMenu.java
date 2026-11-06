package org.unigram.android.settings;

import android.content.Intent;
import android.view.Menu;
import android.view.MenuItem;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.AlertsCreator;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;

public final class UnigramChatMenu {
    public static final int SAVE = 7100;
    public static final int REPEAT = 7101;
    public static final int REPEAT_COPY = 7102;
    public static final int DETAILS = 7103;
    public static final int SHARE_TEXT = 7104;
    public static final int DELETE_FILE = 7105;
    public static final int REPLY_PRIVATE = 7106;
    public static final int FORWARD_NO_AUTHOR = 7107;
    public static final int REMINDER = 7108;
    public static final int TRANSLATE_AI = 7109;
    public static final int COPY_PHOTO = 7110;
    public static final int COPY_STICKER = 7111;
    public static final int COPY_FRAME = 7112;
    public static final int FORMAT_CODE = 7310, FORMAT_MENTION = 7311;
    public static final int HISTORY = 7113, BOOKMARK = 7114;
    public static final int GHOST = 7115;
    public static final int REMOVE_LOCAL = 7116;

    private UnigramChatMenu() {}

    private static boolean enabled(int option) {
        switch (option) {
            case ChatActivity.OPTION_COPY_LINK: return UnigramChatSettings.bool("CopyLink");
            case ChatActivity.OPTION_REPORT_CHAT: return UnigramChatSettings.bool("showReport");
            case ChatActivity.OPTION_TRANSLATE: return UnigramChatSettings.bool("showTranslate");
            case ChatActivity.OPTION_ADD_TO_STICKERS_OR_MASKS: return UnigramChatSettings.bool("AddToStickers");
            case ChatActivity.OPTION_ADD_STICKER_TO_FAVORITES:
            case ChatActivity.OPTION_DELETE_STICKER_FROM_FAVORITES: return UnigramChatSettings.bool("AddToFavorites");
            default: return true;
        }
    }

    public static void fill(MessageObject message, boolean mayForward, boolean maySend,
            ArrayList<CharSequence> titles, ArrayList<Integer> icons, ArrayList<Integer> options) {
        for (int i = options.size() - 1; i >= 0; i--) {
            if (!enabled(options.get(i))) {
                options.remove(i);
                titles.remove(i);
                icons.remove(i);
            }
        }
        if (message == null || message.isSponsored()) return;
        if (message.unigramDeleted) {
            titles.add(org.unigram.android.history.UnigramHistoryActivity.label("Удалить локальную копию", "Remove local copy"));
            icons.add(R.drawable.msg_delete); options.add(REMOVE_LOCAL);
        }
        titles.add(UnigramGhostSettings.title()); icons.add(R.drawable.unigram_ghost); options.add(GHOST);
        if (org.unigram.android.history.UnigramMessageHistory.eligible(message.messageOwner, message.getDialogId())) {
            if (UnigramChatSettings.bool("EnableSaveEditedMessages")) add("showViewHistory", HISTORY, R.drawable.msg_log, titles, icons, options);
            add("ShowAddToBookmark", BOOKMARK, R.drawable.msg_saved, titles, icons, options);
        }
        if (UnigramChatModeration.allowed(message, true)) add("showAdminActions", UnigramChatModeration.ADMIN, R.drawable.msg_admins, titles, icons, options);
        if (UnigramChatModeration.allowed(message, false)) add("showChangePermissions", UnigramChatModeration.PERMISSIONS, R.drawable.msg_permissions, titles, icons, options);
        if (mayForward) {
            if (message.mediaExists || message.attachPathExists) {
                if (message.isPhoto() || message.isSticker()) {
                    add("CopyPhoto", COPY_PHOTO, R.drawable.msg_copy, titles, icons, options);
                    add("CopyPhotoAsSticker", COPY_STICKER, R.drawable.msg_sticker, titles, icons, options);
                } else if (message.isVideo() || message.isGif() || message.isRoundVideo()) {
                    add("MessageMenuCopyFrame", COPY_FRAME, R.drawable.msg_copy, titles, icons, options);
                }
            }
            if (message.getDialogId() < 0 && message.getFromChatId() > 0
                    && message.getFromChatId() != org.telegram.messenger.UserConfig.getInstance(message.currentAccount).getClientUserId()) {
                add("ReplyInPrivate", REPLY_PRIVATE, R.drawable.menu_reply, titles, icons, options);
            }
            add("NoQuoteForward", FORWARD_NO_AUTHOR, R.drawable.msg_forward, titles, icons, options);
            add("SetReminder", REMINDER, R.drawable.msg_calendar2, titles, icons, options);
            add("showAddToSavedMessages", SAVE, R.drawable.msg_saved, titles, icons, options);
            add("showShareMessages", SHARE_TEXT, R.drawable.msg_shareout, titles, icons, options);
            if (maySend) {
                add("showRepeat", REPEAT, R.drawable.msg_retry, titles, icons, options);
                add("RepeatAsCopy", REPEAT_COPY, R.drawable.msg_copy, titles, icons, options);
            }
        }
        if (cachedFile(message) != null) {
            add("showDeleteDownloadedFile", DELETE_FILE, R.drawable.msg_clear, titles, icons, options);
        }
        if (!android.text.TextUtils.isEmpty(message.messageOwner.message) || message.isPoll()) {
            add("TranslateMessageLLM", TRANSLATE_AI, R.drawable.msg_translate, titles, icons, options);
        }
        add("showMessageDetails", DETAILS, R.drawable.msg_info, titles, icons, options);
    }

    private static void add(String key, int action, int icon,
            ArrayList<CharSequence> titles, ArrayList<Integer> icons, ArrayList<Integer> options) {
        if (!UnigramChatSettings.bool(key)) return;
        titles.add(UnigramChatSettings.localized(UnigramChatSettings.metadata(key).optJSONObject("title")));
        icons.add(icon);
        options.add(action);
    }

    public static boolean handle(ChatActivity chat, MessageObject message, int action) {
        if (action == REMOVE_LOCAL) {
            if (message == null || !message.unigramDeleted || chat.getParentActivity() == null) return true;
            final int account = chat.getCurrentAccount(), id = message.getId();
            final long dialogId = message.getDialogId(), owner = chat.getUserConfig().getClientUserId();
            final int epoch = org.unigram.android.history.UnigramMessageHistory.generation(account);
            chat.showDialog(new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                    .setTitle(org.unigram.android.history.UnigramHistoryActivity.label("Удалить локальную копию?", "Remove local copy?"))
                    .setMessage(org.unigram.android.history.UnigramHistoryActivity.label("Удалить сохранённую копию этого сообщения с этого устройства?", "Remove this message's saved copy from this device?"))
                    .setPositiveButton(LocaleController.getString(R.string.Delete), (d, w) -> {
                        if (!org.unigram.android.history.UnigramMessageHistory.active(account, owner, epoch)) return;
                        org.unigram.android.history.UnigramMessageHistory.removeDeleted(account, dialogId, id, success -> {
                            if (!success && chat.getParentActivity() != null && !chat.isPaused())
                                org.telegram.ui.Components.BulletinFactory.of(chat).createSimpleBulletin(R.raw.error,
                                        org.unigram.android.history.UnigramHistoryActivity.label("Не удалось удалить запись", "Could not remove the record")).show();
                        });
                    }).setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
            return true;
        }
        if (action == GHOST) {
            if (message != null) chat.presentFragment(new UnigramGhostSettingsActivity(chat.getCurrentAccount(), UnigramGhostRequests.dialogPeer(chat.getCurrentAccount(), message.getDialogId())));
            return true;
        }
        if (action == HISTORY || action == BOOKMARK) {
            if (message == null) return true;
            if (action == HISTORY) chat.presentFragment(new org.unigram.android.history.UnigramHistoryActivity(
                    chat.getCurrentAccount(), message.getDialogId(), 0, 0,
                    org.unigram.android.history.UnigramHistoryArchive.REVISION, message.getId()));
            else org.unigram.android.history.UnigramMessageHistory.save(chat.getCurrentAccount(), message.messageOwner,
                    message.getDialogId(), org.unigram.android.history.UnigramHistoryArchive.BOOKMARK, success -> {
                if (chat.getParentActivity() != null) org.telegram.ui.Components.BulletinFactory.of(chat)
                        .createSimpleBulletin(success ? R.raw.contact_check : R.raw.error,
                                org.unigram.android.history.UnigramHistoryActivity.label(success ? "Закладка сохранена" : "Не удалось сохранить закладку",
                                        success ? "Bookmark saved" : "Bookmark could not be saved")).show();
            });
            return true;
        }
        if (action == UnigramChatModeration.ADMIN || action == UnigramChatModeration.PERMISSIONS) {
            UnigramChatModeration.open(chat, message, action == UnigramChatModeration.ADMIN);
            return true;
        }
        if ((action < SAVE || action > COPY_FRAME) || action == REPLY_PRIVATE || action == FORWARD_NO_AUTHOR) return false;
        if (message == null || chat.getParentActivity() == null) return true;
        if (action >= COPY_PHOTO && action <= COPY_FRAME) {
            if (chat.isPeerNoForwards() || message.messageOwner.noforwards || message.isVoiceOnce() || message.isRoundOnce()) return true;
            Long frameMs = null;
            if (action == COPY_FRAME) {
                org.telegram.ui.Cells.BaseCell cell = chat.findMessageCell(message.getId(), true);
                org.telegram.ui.Components.AnimatedFileDrawable animation = cell instanceof org.telegram.ui.Cells.ChatMessageCell
                        ? ((org.telegram.ui.Cells.ChatMessageCell) cell).getPhotoImage().getAnimation() : null;
                frameMs = animation == null ? 0L : animation.getCurrentProgressMs();
            }
            UnigramMediaClipboard.copy(UnigramMediaClipboard.source(message), action == COPY_STICKER, frameMs, success -> {
                if (chat.getParentActivity() == null || chat.getFragmentView() == null) return;
                org.telegram.ui.Components.BulletinFactory.of(chat).createSimpleBulletin(
                        success ? R.raw.copy : R.raw.error, UnigramChatSettings.russian()
                                ? (success ? "Изображение скопировано" : "Не удалось скопировать изображение")
                                : (success ? "Image copied" : "Could not copy image")).show();
            });
        } else if (action == TRANSLATE_AI) {
            org.unigram.android.translation.donor.parts.MessageTransKt.translateMessages(chat,
                    java.util.Collections.singletonList(message), org.unigram.android.translation.donor.translate.Translator.providerLLMTranslator);
        } else if (action == REMINDER) {
            ArrayList<MessageObject> messages = messages(chat, message);
            if (chat.isPeerNoForwards() || message.messageOwner.noforwards) return true;
            AlertsCreator.createScheduleDatePickerDialog(chat.getParentActivity(), chat.getUserConfig().getClientUserId(),
                    (notify, date, repeat) -> SendMessagesHelper.getInstance(chat.getCurrentAccount()).sendMessage(
                            messages, chat.getUserConfig().getClientUserId(), false, false, notify, date, repeat,
                            null, -1, 0, 0, null), chat.getResourceProvider());
        } else if (action == SAVE || action == REPEAT || action == REPEAT_COPY) {
            if (chat.isPeerNoForwards() || message.messageOwner.noforwards) return true;
            ArrayList<MessageObject> messages = messages(chat, message);
            long target = action == SAVE ? chat.getUserConfig().getClientUserId() : chat.getDialogId();
            Runnable send = () -> AlertsCreator.ensurePaidMessageConfirmation(chat.getCurrentAccount(), target, messages.size(), stars -> {
                int result = SendMessagesHelper.getInstance(chat.getCurrentAccount()).sendMessage(
                        messages, target, action == REPEAT_COPY, false, true, 0, 0,
                        action == SAVE ? null : chat.getThreadMessage(), -1, stars, 0, null);
                AlertsCreator.showSendMediaAlert(result, chat, null);
            });
            if (action != SAVE && UnigramChatSettings.bool("repeatConfirm")) {
                chat.showDialog(new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                        .setTitle(UnigramChatSettings.russian() ? "Повторить сообщение?" : "Repeat message?")
                        .setPositiveButton(LocaleController.getString(R.string.Send), (d, which) -> send.run())
                        .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
            } else {
                send.run();
            }
        } else if (action == SHARE_TEXT) {
            Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, message.messageOwner.message);
            try {
                chat.getParentActivity().startActivity(Intent.createChooser(intent, null));
            } catch (android.content.ActivityNotFoundException ignored) {
                AndroidUtilities.addToClipboard(message.messageOwner.message);
            }
        } else if (action == DELETE_FILE) {
            File file = cachedFile(message);
            if (file == null) return true;
            FileLoader loader = FileLoader.getInstance(message.currentAccount);
            loader.deleteFiles(new ArrayList<>(java.util.Collections.singletonList(file)), 2);
            loader.getFileLoaderQueue().postRunnable(() -> {
                message.checkMediaExistance();
                AndroidUtilities.runOnUIThread(() -> {
                    chat.getNotificationCenter().postNotificationName(org.telegram.messenger.NotificationCenter.updateInterfaces,
                            org.telegram.messenger.MessagesController.UPDATE_MASK_ALL);
                });
            });
        } else {
            String details = "ID: " + message.getId() + "\nChat: " + message.getDialogId()
                    + "\nDate: " + LocaleController.formatDateTime(message.messageOwner.date, false)
                    + (message.messageOwner.edit_date == 0 ? "" : "\n" + LocaleController.getString(R.string.EditedMessage)
                            + ": " + LocaleController.formatDateTime(message.messageOwner.edit_date, false))
                    + (message.messageOwner.fwd_from == null ? "" : "\n" + (UnigramChatSettings.russian() ? "Переслано" : "Forwarded")
                            + ": " + LocaleController.formatDateTime(message.messageOwner.fwd_from.date, false))
                    + "\n" + message.getFileName();
            chat.showDialog(new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                    .setTitle(UnigramChatSettings.localized(UnigramChatSettings.metadata("showMessageDetails").optJSONObject("title")))
                    .setMessage(details)
                    .setPositiveButton(LocaleController.getString(R.string.OK), null)
                    .setNeutralButton(LocaleController.getString(R.string.Copy), (d, which) -> AndroidUtilities.addToClipboard(details))
                    .create());
        }
        return true;
    }

    private static ArrayList<MessageObject> messages(ChatActivity chat, MessageObject message) {
        ArrayList<MessageObject> result = new ArrayList<>();
        MessageObject.GroupedMessages group = UnigramChatSettings.bool("GroupedMessageMenu") ? chat.getValidGroupedMessage(message) : null;
        if (group == null) result.add(message); else result.addAll(group.messages);
        return result;
    }

    private static File cachedFile(MessageObject message) {
        if (message == null || message.isSending() || message.isEditing()) return null;
        try {
            File file = FileLoader.getInstance(message.currentAccount).getPathToMessage(message.messageOwner).getCanonicalFile();
            if (!file.isFile() && !new File(file.getPath() + ".enc").isFile()) return null;
            for (int type : new int[]{FileLoader.MEDIA_DIR_CACHE, FileLoader.MEDIA_DIR_IMAGE,
                    FileLoader.MEDIA_DIR_AUDIO, FileLoader.MEDIA_DIR_VIDEO, FileLoader.MEDIA_DIR_DOCUMENT}) {
                File directory = FileLoader.checkDirectory(type);
                if (directory != null && file.getPath().startsWith(directory.getCanonicalPath() + File.separator)) return file;
            }
        } catch (java.io.IOException ignored) {
        }
        return null;
    }

    public static final String[] FORMAT_NAMES = {"translate", "bold", "italic", "mono", "code", "strike", "underline", "quote", "spoiler", "link", "mention", "date", "regular"};
    public static final String[] FORMAT_KEYS = {"TextTranslate", "TextBold", "TextItalic", "TextMonospace", "TextMonoCode", "TextStrikethrough", "TextUnderline", "TextQuote", "TextSpoiler", "TextLink", "TextCreateMention", "TextCreateDate", "TextRegular"};

    public static ArrayList<String> formattingOrder() {
        ArrayList<String> order = new ArrayList<>();
        for (String name : UnigramChatSettings.text("TextStyleOrder").split(",")) {
            if (Arrays.asList(FORMAT_NAMES).contains(name) && !order.contains(name)) order.add(name);
        }
        for (String name : FORMAT_NAMES) if (!order.contains(name)) order.add(name);
        return order;
    }

    public static String formattingTitle(String name) {
        int index = Arrays.asList(FORMAT_NAMES).indexOf(name);
        return index < 0 ? "" : UnigramChatSettings.localized(UnigramChatSettings.metadata(FORMAT_KEYS[index]).optJSONObject("title"));
    }

    public static void formatMenu(Menu menu) {
        int[] ids = {R.id.menu_translate, R.id.menu_bold, R.id.menu_italic, R.id.menu_mono, FORMAT_CODE,
                R.id.menu_strike, R.id.menu_underline, R.id.menu_quote, R.id.menu_spoiler,
                R.id.menu_link, FORMAT_MENTION, R.id.menu_date, R.id.menu_regular};
        String[] names = {"translate", "bold", "italic", "mono", "code", "strike", "underline",
                "quote", "spoiler", "link", "mention", "date", "regular"};
        String[] keys = {"TextTranslate", "TextBold", "TextItalic", "TextMonospace", "TextMonoCode", "TextStrikethrough",
                "TextUnderline", "TextQuote", "TextSpoiler", "TextLink", "TextCreateMention", "TextCreateDate", "TextRegular"};
        LinkedHashMap<String, Integer> order = new LinkedHashMap<>();
        for (String name : UnigramChatSettings.text("TextStyleOrder").split(",")) {
            int index = Arrays.asList(names).indexOf(name);
            if (index >= 0) order.put(name, index);
        }
        for (int i = 0; i < names.length; i++) order.putIfAbsent(names[i], i);
        CharSequence[] titles = new CharSequence[ids.length];
        boolean[] enabled = new boolean[ids.length], visible = new boolean[ids.length];
        for (int i = 0; i < ids.length; i++) {
            MenuItem item = menu.findItem(ids[i]);
            if (item != null) { titles[i] = item.getTitle(); enabled[i] = item.isEnabled(); visible[i] = item.isVisible(); }
            menu.removeItem(ids[i]);
        }
        int rank = 6;
        for (int index : order.values()) {
            if (titles[index] != null && UnigramChatSettings.bool(keys[index])) {
                menu.add(R.id.menu_groupbolditalic, ids[index], rank++, titles[index]).setEnabled(enabled[index]).setVisible(visible[index]);
            }
        }
    }
}
