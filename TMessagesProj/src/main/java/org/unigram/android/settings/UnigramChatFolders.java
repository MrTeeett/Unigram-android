package org.unigram.android.settings;

import org.unigram.android.security.UnigramDeviceProfile;
import org.unigram.shared.contracts.UnigramLocalFolders;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.messenger.support.LongSparseIntArray;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

public final class UnigramChatFolders {
    private static final Map<String, UnigramLocalFolders.Options> OPTIONS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, ArrayList<MessagesController.DialogFilter>> SERVER = new HashMap<>();
    private static final Map<String, String> INSTALLED = new HashMap<>();
    private static final Map<Integer, Projection> VIEWS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final class Projection {
        String scope;
        ArrayList<TLGen_Dialog> source, result;
        int size;
        LongSparseIntArray ranks;
    }
    public static void invalidate(int account) { VIEWS.remove(account * 2); VIEWS.remove(account * 2 + 1); }
    private UnigramChatFolders() { }
    public static String title(String key) {
        if (UnigramLocalFolders.folderKey(key)) return UnigramGhostSettings.label("Локальная папка ", "Local folder ") + (Integer.parseInt(key.substring(6)) - 1);
        switch (key) {
            case "FolderOptions": return UnigramGhostSettings.label("Локальные папки и теги", "Local folders and tags");
            case "FolderOrder": return UnigramGhostSettings.label("Порядок локальных папок", "Local folder order");
            case "ArchivePins": return UnigramGhostSettings.label("Закрепления в архиве", "Archive pins");
            default: return UnigramGhostSettings.label("Закрепления в списке чатов", "Chat list pins");
        }
    }
    public static String display(String key, String value) {
        try {
            if (UnigramLocalFolders.folderKey(key)) {
                UnigramLocalFolders.Folder folder = UnigramLocalFolders.folder(value);
                return folder.empty() ? UnigramGhostSettings.label("Пустая ячейка", "Empty slot") : folder.title;
            }
            if (key.equals("FolderOptions")) return UnigramLocalFolders.options(value).enabled
                    ? UnigramGhostSettings.label("Локальные папки включены", "Local folders enabled")
                    : UnigramGhostSettings.label("Локальные папки выключены", "Local folders disabled");
            int count = key.equals("FolderOrder") ? UnigramLocalFolders.order(value).size() : UnigramLocalFolders.pins(value).size();
            return count + UnigramGhostSettings.label(" элементов", " items");
        } catch (IllegalArgumentException invalid) { return UnigramGhostSettings.label("Некорректные настройки", "Invalid settings"); }
    }
    private static String scope(UnigramSettingsFile.Account account) { return account.userId + ":" + account.test; }
    static String key(UnigramSettingsFile.Account account, String name) throws IOException {
        if (!UnigramLocalFolders.owns(name)) throw new IOException("Invalid local folders key");
        return UnigramPremiumSettings.key(account) + "." + name;
    }
    static String state(UnigramSettingsFile.Account account, String name) throws IOException {
        try { return UnigramLocalFolders.validate(name, UnigramPremiumSettings.preferences().getString(key(account, name), "")); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid local folders state", invalid); }
    }
    private static String state(int account, String name) throws IOException { return state(UnigramSettingsTransfer.account(account), name); }
    public static boolean enabled(int account) {
        try {
            UnigramSettingsFile.Account owner = UnigramSettingsTransfer.account(account);
            String key = scope(owner);
            UnigramLocalFolders.Options cached = OPTIONS.get(key);
            if (cached == null) OPTIONS.put(key, cached = UnigramLocalFolders.options(state(owner, "FolderOptions")));
            return cached.enabled;
        } catch (IOException | RuntimeException unavailable) { return false; }
    }
    private static boolean set(int account, String name, String value, boolean refresh) {
        try {
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                UnigramDeviceProfile.requireReady();
                UnigramSettingsFile.Account owner = UnigramSettingsTransfer.account(account);
                UnigramLocalFolders.validate(name, value);
                String storage = key(owner, name), previous = UnigramPremiumSettings.preferences().getString(storage, "");
                if (previous.equals(value)) return true;
                if (!UnigramPremiumSettings.preferences().edit().putString(storage, value).commit()) return false;
                OPTIONS.remove(scope(owner));
                invalidate(account);
                if (!UnigramServerSync.accountFieldChanged(account, owner, "premium." + name)) {
                    UnigramPremiumSettings.preferences().edit().putString(storage, previous).commit();
                    OPTIONS.remove(scope(owner));
                    return false;
                }
                if (refresh) UnigramPremiumSettings.applied(owner);
                return true;
            }
        } catch (IOException | RuntimeException invalid) { return false; }
    }
    public static boolean setEnabled(int account, boolean enabled) {
        try {
            if (enabled && !UnigramPremiumSettings.preferences().contains(key(UnigramSettingsTransfer.account(account), "FolderOptions"))) {
                MessagesController controller = MessagesController.getInstance(account);
                int count = 0;
                for (MessagesController.DialogFilter filter : controller.getDialogFilters()) if (!filter.isDefault()) count++;
                if (!controller.dialogFiltersLoaded || count > UnigramLocalFolders.FOLDERS) return false;
                ArrayList<Integer> order = new ArrayList<>();
                int id = 2;
                for (MessagesController.DialogFilter filter : new ArrayList<>(controller.getDialogFilters())) {
                    if (filter.isDefault()) { order.add(0); continue; }
                    if (!set(account, UnigramLocalFolders.key(id), capture(account, filter).serialize(), false)) return false;
                    order.add(id++);
                }
                if (!order.contains(0)) order.add(0, 0);
                if (!set(account, "FolderOrder", UnigramLocalFolders.order(order), false)) return false;
                for (int folder = 0; folder <= 1; folder++) {
                    ArrayList<String> pins = new ArrayList<>();
                    for (TLGen_Dialog dialog : controller.getDialogs(folder)) if (dialog.pinned) pins.add(peer(account, dialog.id));
                    if (!set(account, folder == 0 ? "FolderPins" : "ArchivePins", UnigramLocalFolders.pins(pins), false)) return false;
                }
            }
            UnigramLocalFolders.Options options = UnigramLocalFolders.options(state(account, "FolderOptions"));
            options.enabled = enabled;
            return set(account, "FolderOptions", options.serialize(), true);
        } catch (IOException | RuntimeException invalid) { return false; }
    }
    public static boolean tags(int account) {
        try { return UnigramLocalFolders.options(state(account, "FolderOptions")).tags; }
        catch (IOException | RuntimeException unavailable) { return false; }
    }
    public static boolean setTags(int account, boolean tags) {
        try {
            UnigramLocalFolders.Options options = UnigramLocalFolders.options(state(account, "FolderOptions"));
            options.tags = tags;
            return set(account, "FolderOptions", options.serialize(), true);
        } catch (IOException | RuntimeException invalid) { return false; }
    }
    private static String peer(int account, long id) {
        if (DialogObject.isEncryptedDialog(id)) return "s" + DialogObject.getEncryptedChatId(id);
        if (DialogObject.isFolderDialogId(id)) return "a1";
        if (id > 0) return "u" + id;
        TLGen_Chat chat = MessagesController.getInstance(account).getChat(-id);
        if (chat == null) throw new IllegalArgumentException("Chat metadata not loaded");
        return (ChatObject.isChannel(chat) ? "c" : "g") + (-id);
    }
    private static long dialog(String peer) {
        long id = Long.parseLong(peer.substring(1));
        return peer.charAt(0) == 'u' ? id : peer.charAt(0) == 's' ? DialogObject.makeEncryptedDialogId(id)
                : peer.charAt(0) == 'a' ? DialogObject.makeFolderDialogId(1) : -id;
    }
    private static UnigramLocalFolders.Folder capture(int account, MessagesController.DialogFilter filter) {
        UnigramLocalFolders.Folder value = new UnigramLocalFolders.Folder();
        value.flags = filter.flags & 255; value.title = filter.name; value.icon = filter.emoticon == null ? "" : filter.emoticon;
        value.color = filter.color; value.staticTitle = filter.title_noanimate;
        ArrayList<TLRPC.MessageEntity> entities = new ArrayList<>(filter.entities);
        entities.sort(Comparator.comparingInt(e -> e.offset));
        ArrayList<String> parts = new ArrayList<>();
        for (TLRPC.MessageEntity entity : entities) if (entity instanceof TLRPC.TL_messageEntityCustomEmoji) {
            parts.add(entity.offset + ":" + entity.length + ":" + ((TLRPC.TL_messageEntityCustomEmoji)entity).document_id);
        }
        value.entities = String.join(",", parts);
        for (long id : filter.alwaysShow) value.always.add(peer(account, id));
        for (long id : filter.neverShow) value.never.add(peer(account, id));
        ArrayList<Long> pins = new ArrayList<>();
        for (int i = 0; i < filter.pinnedDialogs.size(); i++) pins.add(filter.pinnedDialogs.keyAt(i));
        pins.sort(Comparator.comparingInt(id -> filter.pinnedDialogs.get(id)));
        for (long id : pins) {
            String peer = peer(account, id);
            if (!value.always.contains(peer)) value.always.add(peer);
            value.never.remove(peer);
            value.pinned.add(peer);
        }
        UnigramLocalFolders.folder(value.serialize());
        return value;
    }
    public static boolean save(int account, MessagesController.DialogFilter filter) {
        try { return set(account, UnigramLocalFolders.key(filter.id), capture(account, filter).serialize(), true); }
        catch (RuntimeException invalid) { return false; }
    }
    public static boolean remove(int account, int id) {
        try { return set(account, UnigramLocalFolders.key(id), "", true); }
        catch (RuntimeException invalid) { return false; }
    }
    public static boolean saveOrder(int account) {
        ArrayList<Integer> ids = new ArrayList<>();
        for (MessagesController.DialogFilter filter : MessagesController.getInstance(account).getDialogFilters()) ids.add(filter.id);
        return set(account, "FolderOrder", UnigramLocalFolders.order(ids), true);
    }
    public static void install(int account, boolean received) {
        try {
            UnigramSettingsFile.Account owner = UnigramSettingsTransfer.account(account);
            String scope = scope(owner);
            OPTIONS.remove(scope);
            MessagesController controller = MessagesController.getInstance(account);
            if (received) { SERVER.put(scope, new ArrayList<>(controller.dialogFilters)); INSTALLED.remove(scope); }
            if (!enabled(account)) {
                if (INSTALLED.remove(scope) != null) {
                    ArrayList<MessagesController.DialogFilter> server = SERVER.get(scope);
                    if (server != null) controller.dialogFilters = new ArrayList<>(server);
                    else { controller.loadRemoteFilters(true); return; }
                    controller.folderTags = controller.getMainSettings().getBoolean("folderTags", false);
                } else return;
            } else {
                ArrayList<MessagesController.DialogFilter> filters = new ArrayList<>();
                HashMap<Integer, MessagesController.DialogFilter> values = new HashMap<>();
                values.put(0, new MessagesController.DialogFilter());
                values.get(0).name = "";
                String signature = state(owner, "FolderOptions") + "\n" + state(owner, "FolderOrder");
                for (int id = 2; id <= UnigramLocalFolders.FOLDERS + 1; id++) {
                    String raw = state(owner, UnigramLocalFolders.key(id));
                    signature += "\n" + raw.length() + ":" + raw;
                    UnigramLocalFolders.Folder value = UnigramLocalFolders.folder(raw);
                    if (value.empty()) continue;
                    MessagesController.DialogFilter filter = new MessagesController.DialogFilter();
                    filter.unigramLocal = true;
                    filter.unreadCount = filter.pendingUnreadCount = -1;
                    filter.id = id; filter.name = value.title; filter.emoticon = value.icon; filter.flags = value.flags;
                    filter.color = value.color; filter.title_noanimate = value.staticTitle;
                    if (!value.entities.isEmpty()) for (String part : value.entities.split(",")) {
                        String[] item = part.split(":");
                        TLRPC.TL_messageEntityCustomEmoji entity = new TLRPC.TL_messageEntityCustomEmoji();
                        entity.offset = Integer.parseInt(item[0]); entity.length = Integer.parseInt(item[1]); entity.document_id = Long.parseLong(item[2]);
                        filter.entities.add(entity);
                    }
                    for (String peer : value.always) filter.alwaysShow.add(dialog(peer));
                    for (String peer : value.never) filter.neverShow.add(dialog(peer));
                    for (int i = 0; i < value.pinned.size(); i++) filter.pinnedDialogs.put(dialog(value.pinned.get(i)), i);
                    values.put(id, filter);
                }
                controller.folderTags = tags(account);
                if (signature.equals(INSTALLED.get(scope))) return;
                for (int id : UnigramLocalFolders.order(state(owner, "FolderOrder"))) {
                    MessagesController.DialogFilter filter = values.remove(id);
                    if (filter != null) filters.add(filter);
                }
                if (values.containsKey(0)) filters.add(0, values.remove(0));
                for (int id = 2; id <= UnigramLocalFolders.FOLDERS + 1; id++) if (values.containsKey(id)) filters.add(values.get(id));
                if (!SERVER.containsKey(scope)) SERVER.put(scope, new ArrayList<>(controller.dialogFilters));
                controller.dialogFilters = filters;
                INSTALLED.put(scope, signature);
            }
            controller.dialogFiltersById.clear();
            for (MessagesController.DialogFilter filter : controller.dialogFilters) controller.dialogFiltersById.put(filter.id, filter);
            for (int i = 0; i < 2; i++) if (controller.selectedDialogFilter[i] != null) {
                MessagesController.DialogFilter selected = controller.selectedDialogFilter[i];
                controller.selectedDialogFilter[i] = enabled(account) && selected.unigramLocal ? controller.dialogFiltersById.get(selected.id) : null;
            }
            controller.sortDialogs(null);
            MessagesStorage.getInstance(account).setLocalUnreadFilters(controller.dialogFilters);
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.dialogFiltersUpdated);
        } catch (IOException | RuntimeException unavailable) { }
    }
    public static boolean pinned(int account, TLGen_Dialog dialog) {
        if (!enabled(account)) return dialog.pinned;
        try {
            int folder = dialog.folder_id == 1 ? 1 : 0;
            project(account, folder, MessagesController.getInstance(account).getDialogs(folder));
            Projection view = VIEWS.get(account * 2 + folder);
            return view != null && view.ranks.indexOfKey(dialog.id) >= 0;
        } catch (RuntimeException unavailable) { return false; }
    }
    public static ArrayList<TLGen_Dialog> project(int account, int folder, ArrayList<TLGen_Dialog> dialogs) {
        if (!enabled(account) || folder > 1) return dialogs;
        try {
            String scope = scope(UnigramSettingsTransfer.account(account));
            Projection cached = VIEWS.get(account * 2 + folder);
            if (cached != null && cached.scope.equals(scope) && cached.source == dialogs && cached.size == dialogs.size()) return cached.result;
            ArrayList<String> pins = UnigramLocalFolders.pins(state(account, folder == 1 ? "ArchivePins" : "FolderPins"));
            LongSparseIntArray ranks = new LongSparseIntArray();
            for (int i = 0; i < pins.size(); i++) ranks.put(dialog(pins.get(i)), i);
            ArrayList<TLGen_Dialog> result = new ArrayList<>(dialogs);
            result.sort((a, b) -> {
                if ((a instanceof TLGen_Dialog_dialogFolder) != (b instanceof TLGen_Dialog_dialogFolder)) return a instanceof TLGen_Dialog_dialogFolder ? -1 : 1;
                int rank = Integer.compare(ranks.get(a.id, Integer.MAX_VALUE), ranks.get(b.id, Integer.MAX_VALUE));
                if (rank != 0) return rank;
                int unread = UnigramGeneralHooks.compareUnread(a, b);
                if (unread != 0) return unread;
                org.telegram.messenger.MediaDataController media = org.telegram.messenger.MediaDataController.getInstance(account);
                return Long.compare(DialogObject.getLastMessageOrDraftDate(b, media.getDraft(b.id, 0)),
                        DialogObject.getLastMessageOrDraftDate(a, media.getDraft(a.id, 0)));
            });
            Projection view = new Projection();
            view.scope = scope; view.source = dialogs; view.result = result; view.size = dialogs.size(); view.ranks = ranks;
            VIEWS.put(account * 2 + folder, view);
            return result;
        } catch (IOException | RuntimeException unavailable) { return dialogs; }
    }
    public static boolean pin(int account, long id, boolean pin) {
        TLGen_Dialog dialog = MessagesController.getInstance(account).dialogs_dict.get(id);
        if (dialog == null) return false;
        try {
            String key = dialog.folder_id == 1 ? "ArchivePins" : "FolderPins", peer = peer(account, id);
            ArrayList<String> pins = UnigramLocalFolders.pins(state(account, key));
            pins.remove(peer); if (pin) pins.add(0, peer);
            return set(account, key, UnigramLocalFolders.pins(pins), true);
        } catch (IOException | RuntimeException invalid) { return false; }
    }
    public static boolean swap(int account, int folder, long from, long to) {
        try {
            String key = folder == 1 ? "ArchivePins" : "FolderPins";
            ArrayList<String> pins = UnigramLocalFolders.pins(state(account, key));
            int a = pins.indexOf(peer(account, from)), b = pins.indexOf(peer(account, to));
            if (a < 0 || b < 0) return false;
            Collections.swap(pins, a, b);
            return set(account, key, UnigramLocalFolders.pins(pins), true);
        } catch (IOException | RuntimeException invalid) { return false; }
    }
}
