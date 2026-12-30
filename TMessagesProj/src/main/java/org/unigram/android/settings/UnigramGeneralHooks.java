package org.unigram.android.settings;

import java.text.Normalizer;

import android.text.TextUtils;

import org.telegram.messenger.DialogObject;

import org.telegram.messenger.MessageObject;

import org.telegram.messenger.FileLoader;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.Components.VideoPlayer;

import java.util.ArrayList;
import java.util.Locale;

public final class UnigramGeneralHooks {
    private UnigramGeneralHooks() {}

    public static boolean blockAutomaticDownload(TLRPC.Document document) {
        if (document == null) return false;
        return UnigramGeneralFilePolicy.blocked(FileLoader.getDocumentFileName(document), document.mime_type,
                UnigramGeneralSettings.bool("Win32ExecutableFiles"), UnigramGeneralSettings.bool("ArchiveFiles"));
    }

    public static int compareUnread(TLGen_Dialog first, TLGen_Dialog second) {
        if (!UnigramGeneralSettings.boolForDisplay("SortByUnread")) return 0;
        boolean firstUnread = first.unread_mark || first.unread_count > 0;
        boolean secondUnread = second.unread_mark || second.unread_count > 0;
        return Boolean.compare(secondUnread, firstUnread);
    }

    public static VideoPlayer.Quality defaultVideoQuality(ArrayList<VideoPlayer.Quality> qualities) {
        int mode = UnigramGeneralSettings.integer("DefaultHlsVideoQuality");
        if (mode == 0 || qualities == null) return null;
        int[] limits = {Integer.MAX_VALUE, Integer.MAX_VALUE, 1440, 1080, 720, 144};
        VideoPlayer.Quality best = null;
        VideoPlayer.Quality lowest = null;
        for (VideoPlayer.Quality quality : qualities) {
            if (mode == 1 && quality.original) return quality;
            if (quality.original) continue;
            if (lowest == null || quality.p() < lowest.p()) lowest = quality;
            if (quality.p() <= limits[mode] && (best == null || quality.p() > best.p())) best = quality;
        }
        return best != null ? best : lowest;
    }

    public static CharSequence dialogTitle(int account, CharSequence folder, CharSequence fallback) {
        if (UnigramGeneralSettings.boolForDisplay("FolderNameAsTitle") && folder != null && folder.length() > 0) return folder;
        if (UnigramGeneralSettings.boolForDisplay("CustomTitleUserName")) {
            TLGen_User user = UserConfig.getInstance(account).getCurrentUser();
            if (user != null) return UserObject.getUserName(user);
        }
        String custom = UnigramGeneralSettings.textForDisplay("CustomTitle");
        if ("NX".equals(custom)) custom = "Unigram";
        return custom.isEmpty() ? fallback : custom;
    }

    public static String profileIdentity(int account, long userId, long chatId) {
        long id = userId != 0 ? userId : chatId;
        int dc = 0;
        if (userId != 0) {
            TLGen_User user = MessagesController.getInstance(account).getUser(userId);
            if (user != null && user.photo != null) dc = user.photo.dc_id;
        } else {
            TLGen_Chat chat = MessagesController.getInstance(account).getChat(chatId);
            if (chat != null && chat.photo != null) dc = chat.photo.dc_id;
            if (UnigramGeneralSettings.integerForDisplay("IdDcType") == 2) {
                id = ChatObject.isChannel(chat) ? -1_000_000_000_000L - chatId : -chatId;
            }
        }
        return "ID: " + id + (UnigramGeneralSettings.russian() ? " · DC фото: " : " · Photo DC: ")
                + (dc > 0 ? Integer.toString(dc) : "—");
    }
    public static int mapPreviewProvider() {
        int value = UnigramGeneralSettings.integer("MapPreviewProvider");
        return value == 0 ? 2 : value == 1 ? 1 : -1;
    }

    public static boolean fixDriftingForGoogleMaps() {
        return !UnigramGeneralSettings.bool("useOSMDroidMap")
                && UnigramGeneralSettings.bool("mapDriftingFixForGoogleMaps");
    }

    public static String getChatFolderName(MessageObject message) {
        String chatName = "Unknown";

        if (message == null) {
            return chatName;
        }

        long peerId = MessageObject.getPeerId(message.messageOwner.peer_id);
        int currentAccount = message.currentAccount;

        if (DialogObject.isUserDialog(peerId)) {
            TLGen_User user = MessagesController.getInstance(currentAccount).getUser(peerId);
            if (user != null) {
                chatName = UserObject.getUserName(user);
            }
        } else {
            TLGen_Chat chat = MessagesController.getInstance(currentAccount).getChat(-peerId);
            if (chat != null) {
                chatName = chat.title;
            }
        }

        // Normalize Unicode to avoid issues with combined characters
        chatName = Normalizer.normalize(chatName, Normalizer.Form.NFKC);

        // Remove all invisible characters (U+200B - U+206F)
        chatName = chatName.replaceAll("[\\u200B-\\u206F]", "");

        // Replace invalid file system characters
        chatName = chatName.replaceAll("[\\p{Cc}\\p{Cf}\\\\/:*?\"<>|]", "_");

        // Trim spaces and remove leading/trailing dots (Windows does not allow filenames ending with '.')
        chatName = chatName.trim().replaceAll("^\\.+|\\.+$", "");

        // If the cleaned name is empty, use the peer ID instead
        if (TextUtils.isEmpty(chatName)) {
            chatName = String.valueOf(peerId);
        }

        return chatName;
    }

    public static String downloadFolder(MessageObject message) {
        String folder = UnigramGeneralSettings.text("customSavePath");
        if (message != null && UnigramGeneralSettings.bool("SaveToChatSubfolder")) {
            String chat = getChatFolderName(message);
            folder = folder.isEmpty() ? chat : folder + java.io.File.separator + chat;
        }
        return folder;
    }

}
