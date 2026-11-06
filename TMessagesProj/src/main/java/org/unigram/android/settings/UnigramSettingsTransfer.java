package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;

import org.unigram.android.security.UnigramDeviceProfile;
import org.unigram.android.security.UnigramEncryptedPreferences;
import org.unigram.android.security.UnigramSecretStore;
import org.unigram.android.translation.donor.config.ConfigItem;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class UnigramSettingsTransfer {
    public static final Object WRITER_LOCK = new Object();
    private static boolean applying;
    static boolean isApplying() { return applying; }
    private static final String SELECTION = "nx-settings-transfer-v1";
    private static final UnigramSettingsSync.Platform PLATFORM = UnigramSettingsSync.Platform.ANDROID;

    private UnigramSettingsTransfer() { }

    private static SharedPreferences preferences(String name) {
        return ApplicationLoader.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    public static UnigramSettingsSync.Selection selection() {
        synchronized (WRITER_LOCK) {
            Map<String, UnigramSettingsSync.Direction> categories = new TreeMap<>(), fields = new TreeMap<>();
            for (Map.Entry<String, ?> entry : preferences(SELECTION).getAll().entrySet()) {
                boolean category = entry.getKey().startsWith("category.");
                boolean field = entry.getKey().startsWith("field.");
                if (!category && !field) continue;
                if (!(entry.getValue() instanceof String)) throw new IllegalStateException("Invalid transfer selection");
                String id = entry.getKey().substring(category ? 9 : 6);
                (category ? categories : fields).put(id, UnigramSettingsSync.parseDirection((String) entry.getValue()));
            }
            return new UnigramSettingsSync.Selection(false, false, categories, fields);
        }
    }

    public static void select(String id, boolean category, UnigramSettingsSync.Direction direction) throws IOException {
        synchronized (WRITER_LOCK) {
            UnigramDeviceProfile.requireReady();
            UnigramSettingsSync.Selection old = selection();
            Map<String, UnigramSettingsSync.Direction> categories = new TreeMap<>(old.categories), fields = new TreeMap<>(old.fields);
            (category ? categories : fields).put(id, direction);
            new UnigramSettingsSync.Selection(false, false, categories, fields);
            if (!preferences(SELECTION).edit().putString((category ? "category." : "field.") + id,
                    direction.name().toLowerCase(Locale.ROOT)).commit()) throw failed();
            UnigramServerSync.policyChanged();
            UnigramBotSync.policyChanged();
        }
    }

    public static boolean selected(UnigramSettingsSync.Field field, UnigramSettingsSync.Selection selection) {
        return UnigramSettingsTransferSelection.selected(field, PLATFORM, selection);
    }

    public static void setSelected(String id, boolean enabled) throws IOException {
        setSelected(Collections.singletonList(id), enabled);
    }

    public static void setSelected(java.util.Collection<String> ids, boolean enabled) throws IOException {
        synchronized (WRITER_LOCK) {
            UnigramDeviceProfile.requireReady();
            UnigramSettingsSync.Selection selected = UnigramSettingsTransferSelection.withFields(selection(), ids, PLATFORM, enabled);
            SharedPreferences.Editor editor = preferences(SELECTION).edit();
            for (Map.Entry<String, UnigramSettingsSync.Direction> entry : selected.categories.entrySet()) {
                editor.putString("category." + entry.getKey(), entry.getValue().name().toLowerCase(Locale.ROOT));
            }
            for (Map.Entry<String, UnigramSettingsSync.Direction> entry : selected.fields.entrySet()) {
                editor.putString("field." + entry.getKey(), entry.getValue().name().toLowerCase(Locale.ROOT));
            }
            if (!editor.commit()) throw failed();
            UnigramServerSync.policyChanged();
            UnigramBotSync.policyChanged();
        }
    }

    public static UnigramSettingsFile.Account account(int slot) throws IOException {
        long user = UserConfig.getInstance(slot).getClientUserId();
        if (user <= 0) throw failed();
        return new UnigramSettingsFile.Account(user, ConnectionsManager.getInstance(slot).isTestBackend());
    }

    public static UnigramSettingsFile.Document snapshot(int slot) throws IOException {
        synchronized (WRITER_LOCK) {
            UnigramDeviceProfile.requireReady();
            Store store = new Store(slot, null);
            if (store.pending() != null) throw failed();
            return UnigramSettingsFile.project(account(slot), PLATFORM, store, selection());
        }
    }

    public static UnigramSettingsFile.Document syncSnapshot(int slot) throws IOException {
        synchronized (WRITER_LOCK) {
            UnigramDeviceProfile.requireReady();
            Store store = new Store(slot, null);
            if (store.pending() != null) throw failed();
            UnigramSettingsSync.Selection selected = selection();
            UnigramSettingsSync.Selection effective = new UnigramSettingsSync.Selection(true, false, selected.categories, selected.fields);
            Map<String, UnigramSettingsSync.Direction> fields = new TreeMap<>();
            for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) {
                boolean allowed = org.unigram.shared.contracts.UnigramSyncClient.allows(field, PLATFORM, UnigramSettingsSync.Operation.SEND,
                        effective)
                    || org.unigram.shared.contracts.UnigramSyncClient.allows(field, PLATFORM, UnigramSettingsSync.Operation.RECEIVE,
                        effective);
                if (transferable(field)) fields.put(field.id, allowed ? UnigramSettingsSync.Direction.BOTH : UnigramSettingsSync.Direction.OFF);
            }
            Map<String, UnigramSettingsSync.Direction> categories = new TreeMap<>();
            for (String category : new String[]{"appearance", "chats", "messages", "translation", "history", "ghost", "premium", "network", "resources", "apiKeys"}) categories.put(category, UnigramSettingsSync.Direction.BOTH);
            return UnigramSettingsFile.project(account(slot), PLATFORM, store,
                    new UnigramSettingsSync.Selection(true, false, categories, fields));
        }
    }

    public static UnigramSettingsFile.Preview syncPreview(int slot, UnigramSettingsFile.Document document, Set<String> deleted) throws IOException {
        synchronized (WRITER_LOCK) {
            UnigramDeviceProfile.requireReady();
            return UnigramSettingsFile.previewSync(document, account(slot), PLATFORM, new Store(slot, null),
                    selection(), Collections.emptySet(), deleted);
        }
    }

    public static UnigramSettingsFile.Preview preview(int slot, UnigramSettingsFile.Document document,
            Set<String> replace) throws IOException {
        synchronized (WRITER_LOCK) {
            UnigramDeviceProfile.requireReady();
            Store store = new Store(slot, null);
            if (store.pending() != null) throw failed();
            return UnigramSettingsFile.preview(document, account(slot), PLATFORM, store, selection(), replace);
        }
    }

    public static void apply(int slot, UnigramSettingsFile.Preview preview, Set<String> approved) throws IOException {
        synchronized (WRITER_LOCK) {
            UnigramDeviceProfile.requireReady();
            Store store = new Store(slot, null);
            try {
                applying = true;
                try { UnigramSettingsFile.apply(preview, store, selection(), approved); }
                finally { applying = false; }
                UnigramServerSync.imported(slot, preview, approved);
            }
            catch (IOException | RuntimeException failure) {
                try { if (store.pending() != null) UnigramDeviceProfile.fail(); }
                catch (IOException unreadable) { UnigramDeviceProfile.fail(); }
                throw failure;
            }
        }
    }

    public static boolean recoverBeforeStartup(Context context) {
        synchronized (WRITER_LOCK) {
            try {
                UnigramSettingsJournal journal = new UnigramSettingsJournal(context);
                UnigramSettingsFile.Checkpoint checkpoint = journal.read();
                if (checkpoint == null) return true;
                // Recovery runs before live accounts exist. Ghost state uses
                // the account stored in this device's authenticated journal;
                // the existing namespaces remain application-wide. The native
                // platform and registry still constrain every recovered field.
                UnigramSettingsFile.recover(new Store(-1, checkpoint.account));
                return true;
            } catch (IOException | RuntimeException failure) {
                UnigramDeviceProfile.fail();
                return false;
            }
        }
    }

    public static boolean transferable(UnigramSettingsSync.Field field) {
        return UnigramSettingsSync.evaluate(field.id, PLATFORM, UnigramSettingsSync.Operation.EXPORT, true, false, false,
                UnigramSettingsSync.Direction.BOTH, UnigramSettingsSync.Direction.BOTH) == UnigramSettingsSync.Decision.ALLOW;
    }

    public static String title(UnigramSettingsSync.Field field) {
        if ("premium".equals(field.source)) {
            if (org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key)) return UnigramChatFolders.title(field.key);
            int slot = org.unigram.shared.contracts.UnigramQuickReply.slot(field.key);
            return slot < 1 ? UnigramGhostSettings.label("Локальный Premium и редакторы", "Local Premium and editors")
                    : UnigramGhostSettings.label("Быстрый ответ: шаблон ", "Quick reply: template ") + slot;
        }
        if ("ghost".equals(field.source)) return UnigramGhostSettings.label("Режим призрака и исключения для чатов", "Ghost mode and chat exceptions");
        if ("general".equals(field.source)) return UnigramGeneralSettings.localized(UnigramGeneralSettings.metadata(field.key).optJSONObject("title"));
        if ("chats".equals(field.source)) return UnigramChatSettings.localized(UnigramChatSettings.metadata(field.key).optJSONObject("title"));
        if ("showTranslate".equals(field.key)) return LocaleController.getString(org.telegram.messenger.R.string.ShowTranslateButton);
        if ("TransToLang".equals(field.key)) return LocaleController.getString(org.telegram.messenger.R.string.TranslateTo);
        if ("TransInputToLang".equals(field.key)) return UnigramGeneralSettings.russian() ? "Язык перевода ввода" : "Input translation language";
        if (field.key.startsWith("LlmProvider") && (field.key.endsWith("Key") || field.key.endsWith("Model"))) {
            String provider = field.key.substring(11, field.key.length() - (field.key.endsWith("Key") ? 3 : 5));
            return provider + (field.secret ? UnigramGeneralSettings.russian() ? " · API-ключ" : " · API key"
                    : UnigramGeneralSettings.russian() ? " · модель" : " · model");
        }
        return LocaleController.getString(field.key);
    }

    public static String selectionTitle(UnigramSettingsSync.Field field) {
        switch (field.id) {
            case "general.AlwaysShowDownloadIcon": return UnigramGeneralSettings.russian() ? "Значок загрузок" : "Downloads icon";
            case "general.ArchiveFiles": return UnigramGeneralSettings.russian() ? "Автозагрузка архивов" : "Archive auto-download";
            case "general.CustomTitleUserName": return UnigramGeneralSettings.russian() ? "Имя в заголовке" : "Account name in title";
            case "general.DefaultHlsVideoQuality": return UnigramGeneralSettings.russian() ? "Качество HLS-видео" : "HLS video quality";
            case "general.DisableBotOpenButton": return UnigramGeneralSettings.russian() ? "Кнопка открытия бота" : "Bot launch button";
            case "general.DoNotUnarchiveBySwipe": return UnigramGeneralSettings.russian() ? "Разархивирование свайпом" : "Swipe to unarchive";
            case "general.FolderNameAsTitle": return UnigramGeneralSettings.russian() ? "Папка в заголовке" : "Folder name in title";
            case "general.HideArchive": return UnigramGeneralSettings.russian() ? "Архив в списке чатов" : "Archive in chat list";
            case "general.HideBottomNavigationBar": return UnigramGeneralSettings.russian() ? "Нижняя панель навигации" : "Bottom navigation bar";
            case "general.HidePremiumSection": return UnigramGeneralSettings.russian() ? "Раздел Premium" : "Premium section";
            case "general.IgnoreUnreadCount": return UnigramGeneralSettings.russian() ? "Счётчик непрочитанных" : "Unread count";
            case "general.MediaPreview": return UnigramGeneralSettings.russian() ? "Медиа в списке чатов" : "Media in chat list";
            case "general.MtProtoTimezoneOffset": return UnigramGeneralSettings.russian() ? "Смещение часового пояса" : "Time zone offset";
            case "general.PreferCommonGroupsTab": return UnigramGeneralSettings.russian() ? "Вкладка «Группы»" : "Groups tab";
            case "general.PushServiceTypeInAppDialog": return UnigramGeneralSettings.russian() ? "Постоянное уведомление" : "Persistent notification";
            case "general.SaveToChatSubfolder": return UnigramGeneralSettings.russian() ? "Вложения по папкам чатов" : "Attachments in chat folders";
            case "general.ShowStickersRowToplevel": return UnigramGeneralSettings.russian() ? "Раздел стикеров и эмодзи" : "Stickers and emoji section";
            case "general.Win32ExecutableFiles": return UnigramGeneralSettings.russian() ? "Автозагрузка Win32-файлов" : "Win32 file auto-download";
            case "general.disableNotificationBubbles": return UnigramGeneralSettings.russian() ? "Всплывающие уведомления" : "Notification bubbles";
            case "general.mapDriftingFixForGoogleMaps": return UnigramGeneralSettings.russian() ? "Поправка координат Google" : "Google coordinate correction";
            case "chats.ConfirmAVMessage": return UnigramGeneralSettings.russian() ? "Подтверждение видео/голоса" : "Confirm video/voice messages";
            case "chats.ConfirmAllLinks": return UnigramGeneralSettings.russian() ? "Подтверждение ссылок" : "Confirm inline links";
            case "chats.CustomEditedMessage": return UnigramGeneralSettings.russian() ? "Подпись «изменено»" : "Edited message label";
            case "chats.DateOfForwardedMsg": return UnigramGeneralSettings.russian() ? "Дата пересланных сообщений" : "Forwarded message date";
            case "chats.DeleteChatForBothSides": return UnigramGeneralSettings.russian() ? "Удаление для обеих сторон" : "Delete for both sides";
            case "chats.DisableChannelMuteButton": return UnigramGeneralSettings.russian() ? "Нижняя панель канала" : "Channel bottom bar";
            case "chats.DisableClickCommandToSend": return UnigramGeneralSettings.russian() ? "Подтверждение команд бота" : "Confirm bot commands";
            case "chats.DisableLinkPreviewByDefault": return UnigramGeneralSettings.russian() ? "Предпросмотр ссылок" : "Link preview";
            case "chats.DisablePreviewVideoSoundShortcut": return UnigramGeneralSettings.russian() ? "Звук видео клавишами" : "Video sound via volume keys";
            case "chats.DontAutoPlayNextVoice": return UnigramGeneralSettings.russian() ? "Автопереход к голосовым" : "Auto-play next voice message";
            case "chats.DontSendGreetingSticker": return UnigramGeneralSettings.russian() ? "Приветственный стикер" : "Greeting sticker";
            case "chats.EnableSaveDeletedMessages": return UnigramGeneralSettings.russian() ? "Сохранение удалённых" : "Save deleted messages";
            case "chats.HideBotButtonInInputField": return UnigramGeneralSettings.russian() ? "Кнопка бота в поле ввода" : "Bot button in input";
            case "chats.HideKeyboardOnChatScroll": return UnigramGeneralSettings.russian() ? "Клавиатура при прокрутке" : "Keyboard while scrolling";
            case "chats.HideShareButtonInChannel": return UnigramGeneralSettings.russian() ? "Кнопка «Поделиться»" : "Share button";
            case "chats.LocalTranscriptionFlashAttention": return UnigramGeneralSettings.russian() ? "Экономия памяти распознавания" : "Transcription memory saving";
            case "chats.SearchHashtagDefaultPageChannel": return UnigramGeneralSettings.russian() ? "Поиск хэштегов в каналах" : "Hashtag search in channels";
            case "chats.SearchHashtagDefaultPageChat": return UnigramGeneralSettings.russian() ? "Поиск хэштегов в чатах" : "Hashtag search in chats";
            case "chats.SendCommentAfterForward": return UnigramGeneralSettings.russian() ? "Комментарий при пересылке" : "Comment after forwarding";
            case "chats.ShowFullAbout": return UnigramGeneralSettings.russian() ? "Развёрнутое описание чатов" : "Expanded chat description";
            case "chats.ShowQuickReplyInBotCommands": return UnigramGeneralSettings.russian() ? "Кнопка быстрого ответа" : "Quick reply button";
            case "chats.ShowSendAsUnderMessageHint": return UnigramGeneralSettings.russian() ? "Отправитель под подсказкой" : "Sender below input hint";
            case "chats.ShowTimeHint": return UnigramGeneralSettings.russian() ? "Подробности по времени" : "Tap time for details";
            case "chats.SkipOpenLinkConfirm": return UnigramGeneralSettings.russian() ? "Открытие ссылок без запроса" : "Open links without asking";
            case "chats.TypeMessageHintUseGroupName": return UnigramGeneralSettings.russian() ? "Имя группы в подсказке" : "Group name in input hint";
            case "chats.UseEditedIcon": return UnigramGeneralSettings.russian() ? "Значок «изменено»" : "Edited message icon";
            case "chats.disableSwipeToNextChannel": return UnigramGeneralSettings.russian() ? "Переход к следующему каналу" : "Swipe to next channel";
            case "chats.disableSwipeToNextTopic": return UnigramGeneralSettings.russian() ? "Переход к следующей теме" : "Swipe to next topic";
            case "chats.hideSendAsChannel": return UnigramGeneralSettings.russian() ? "Отправка от имени канала" : "Send as channel";
            case "chats.rememberAllBackMessages": return UnigramGeneralSettings.russian() ? "История переходов к ответам" : "Reply navigation history";
            case "chats.repeatConfirm": return UnigramGeneralSettings.russian() ? "Подтверждение повтора" : "Confirm resending";
            case "chats.showSpoilersDirectly": return UnigramGeneralSettings.russian() ? "Содержимое спойлеров" : "Reveal spoilers";
            case "chats.unreadBadgeOnBackButton": return UnigramGeneralSettings.russian() ? "Счётчик на кнопке «Назад»" : "Unread count on Back";
            case "translator.EnableSeparateArticleTranslator": return UnigramGeneralSettings.russian() ? "Переводчик статей" : "Article translation provider";
            case "translator.TransInputToLang": return UnigramGeneralSettings.russian() ? "Язык перевода ввода" : "Input translation language";
            default: return title(field);
        }
    }

    public static String display(UnigramSettingsSync.Field field, String value) {
        if ("ghost".equals(field.source)) return UnigramGhostSettings.display(value);
        if ("premium".equals(field.source)) {
            if (org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key)) return UnigramChatFolders.display(field.key, value);
            if (org.unigram.shared.contracts.UnigramQuickReply.slot(field.key) < 1) return UnigramPremiumSettings.display(value);
            try {
                org.unigram.shared.contracts.UnigramQuickReply.Reply reply = org.unigram.shared.contracts.UnigramQuickReply.parse(value);
                return reply.empty() ? UnigramGhostSettings.label("Пустой шаблон", "Empty template") : reply.title + "\n" + reply.text;
            } catch (IllegalArgumentException invalid) { return UnigramGhostSettings.label("Некорректный шаблон", "Invalid template"); }
        }
        if (field.secret) return "[secret]";
        if (field.kind == UnigramSettingsSync.Kind.BOOLEAN) return "true".equals(value)
                ? UnigramGeneralSettings.russian() ? "Включено" : "Enabled"
                : UnigramGeneralSettings.russian() ? "Выключено" : "Disabled";
        if (field.kind != UnigramSettingsSync.Kind.ENUM) return value;
        try {
            int nativeValue = Integer.parseInt(value);
            if (!"translator".equals(field.source)) {
                org.json.JSONObject row = "general".equals(field.source) ? UnigramGeneralSettings.metadata(field.key) : UnigramChatSettings.metadata(field.key);
                int index = nativeValue;
                org.json.JSONArray values = row.optJSONArray("values");
                if (values != null) {
                    index = -1;
                    for (int i = 0; i < values.length(); i++) if (values.optInt(i) == nativeValue) index = i;
                }
                org.json.JSONObject choices = row.optJSONObject("choices");
                org.json.JSONArray titles = choices.optJSONArray(UnigramGeneralSettings.russian() ? "ru" : "en");
                if (titles == null) titles = choices.optJSONArray("en");
                return titles != null && index >= 0 && index < titles.length() ? titles.optString(index) : value;
            }
            if ("TranslatorMode".equals(field.key)) {
                String[] keys = {"TranslatorWithOriginalTextOff", "TranslatorWithOriginalTextManualOnly", "TranslatorWithOriginalTextOn"};
                return LocaleController.getString(keys[nativeValue]);
            }
            if ("LlmContextSize".equals(field.key)) return new String[]{"1", "3", "5", "7", "10"}[nativeValue];
            return String.valueOf(UnigramSettingsSync.toWire(field, nativeValue, false));
        } catch (RuntimeException invalid) { return value; }
    }

    private static String secret(UnigramSettingsSync.Field field) throws IOException {
        try {
            String value = UnigramSecretStore.get(ApplicationLoader.applicationContext,
                    "translation_nagram_" + field.key.toLowerCase(Locale.ROOT));
            String legacy = "DeepLTranslateKey".equals(field.key) ? "translation_deepl"
                    : "GoogleCloudTransKey".equals(field.key) ? "translation_google_cloud" : null;
            if (value == null && legacy != null && !preferences("nx_nagram_translation").getBoolean("migrated_" + field.key, false)) {
                String record = UnigramSecretStore.get(ApplicationLoader.applicationContext, legacy);
                if (record != null) {
                    try {
                        org.json.JSONObject saved = new org.json.JSONObject(record);
                        if (saved.optInt("version") != 1) throw failed();
                        value = saved.optString("api_key", "");
                    } catch (org.json.JSONException e) { throw failed(); }
                }
            }
            return value == null ? "" : value;
        } catch (UnigramSecretStore.StoreException e) { throw failed(); }
    }

    private static Object nativeValue(UnigramSettingsSync.Field field, Object value) throws IOException {
        UnigramSettingsSync.toWire(field, value, field.secret);
        if (field.kind == UnigramSettingsSync.Kind.INTEGER || field.kind == UnigramSettingsSync.Kind.ENUM) {
            long integer = ((Number) value).longValue();
            if (integer < Integer.MIN_VALUE || integer > Integer.MAX_VALUE) throw failed();
            return (int) integer;
        }
        if (field.kind == UnigramSettingsSync.Kind.NUMBER) return ((Number) value).floatValue();
        if ("premium".equals(field.source)) {
            if (org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key)) {
                try { return org.unigram.shared.contracts.UnigramLocalFolders.validate(field.key, (String)value); }
                catch (IllegalArgumentException invalid) { throw failed(); }
            }
            try { return org.unigram.shared.contracts.UnigramQuickReply.slot(field.key) > 0
                    ? org.unigram.shared.contracts.UnigramQuickReply.parse((String)value).serialize()
                    : org.unigram.shared.contracts.UnigramLocalPremium.parse((String)value).serialize(); }
            catch (IllegalArgumentException invalid) { throw failed(); }
        }
        if ("ghost".equals(field.source)) {
            try { return org.unigram.shared.contracts.UnigramGhostMode.parse((String)value).serialize(); }
            catch (IllegalArgumentException invalid) { throw failed(); }
        }
        if (!"translator".equals(field.source) && value instanceof String && ((String) value).length() > 1024) throw failed();
        return value;
    }

    private static void writePreferences(String name, Map<String, Object> values) throws IOException {
        if (values.isEmpty()) return;
        SharedPreferences preferences = preferences(name);
        if (!(preferences instanceof UnigramEncryptedPreferences)
                || !((UnigramEncryptedPreferences) preferences).commitSilently(values)) throw failed();
    }

    private static final class Store implements UnigramSettingsFile.Store {
        private final int slot;
        private final UnigramSettingsFile.Account recoveryAccount;
        private final UnigramSettingsJournal journal;
        private final Map<String, Set<String>> changed = new HashMap<>();
        private UnigramSettingsFile.Account ghostAccount;
        private UnigramSettingsFile.Account premiumAccount;

        Store(int slot, UnigramSettingsFile.Account recoveryAccount) throws IOException {
            this.slot = slot;
            this.recoveryAccount = recoveryAccount;
            journal = new UnigramSettingsJournal(ApplicationLoader.applicationContext);
        }

        @Override public UnigramSettingsFile.Account account() {
            try { return recoveryAccount != null ? recoveryAccount : UnigramSettingsTransfer.account(slot); }
            catch (IOException e) { return null; }
        }
        @Override public boolean overridden(String id) { return preferences(SELECTION).getBoolean("override." + id, false); }
        @Override public Object read(UnigramSettingsSync.Field field) throws IOException {
            if (field.secret) return secret(field);
            if ("ghost".equals(field.source)) return UnigramGhostSettings.state(account());
            if ("premium".equals(field.source) && org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key)) return UnigramChatFolders.state(account(), field.key);
            if ("premium".equals(field.source)) return org.unigram.shared.contracts.UnigramQuickReply.slot(field.key) > 0
                    ? UnigramQuickReplies.state(account(), field.key) : UnigramPremiumSettings.state(account());
            if ("general".equals(field.source)) {
                return field.kind == UnigramSettingsSync.Kind.BOOLEAN ? UnigramGeneralSettings.bool(field.key)
                        : field.kind == UnigramSettingsSync.Kind.ENUM ? UnigramGeneralSettings.integer(field.key) : UnigramGeneralSettings.text(field.key);
            }
            if ("chats".equals(field.source)) {
                return field.kind == UnigramSettingsSync.Kind.BOOLEAN ? UnigramChatSettings.bool(field.key)
                        : field.kind == UnigramSettingsSync.Kind.ENUM ? UnigramChatSettings.integer(field.key) : UnigramChatSettings.text(field.key);
            }
            SharedPreferences preferences = ConfigItem.preferences();
            switch (field.kind) {
                case BOOLEAN: return preferences.getBoolean(field.key, (Boolean) field.nativeDefault);
                case ENUM: case INTEGER: return preferences.getInt(field.key, ((Number) field.nativeDefault).intValue());
                case NUMBER: return preferences.getFloat(field.key, ((Number) field.nativeDefault).floatValue());
                default: return preferences.getString(field.key, (String) field.nativeDefault);
            }
        }
        @Override public UnigramSettingsFile.Checkpoint pending() throws IOException { return journal.read(); }
        @Override public void checkpoint(UnigramSettingsFile.Checkpoint checkpoint) throws IOException { journal.checkpoint(checkpoint); }
        @Override public void clear() throws IOException { journal.commit(); }
        @Override public void write(Map<String, Object> values) throws IOException {
            Map<String, Object> general = new TreeMap<>(), chats = new TreeMap<>(), translation = new TreeMap<>(), secrets = new TreeMap<>(), ghost = new TreeMap<>(), premium = new TreeMap<>();
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                UnigramSettingsSync.Field field = UnigramSettingsSync.find(entry.getKey());
                if (field == null || !transferable(field) || "network".equals(field.category) || "resources".equals(field.category)) throw failed();
                if (field.secret) secrets.put(field.key, entry.getValue());
                else if ("premium".equals(field.source)) {
                    premiumAccount = account();
                    premium.put(org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key) ? UnigramChatFolders.key(premiumAccount, field.key)
                            : org.unigram.shared.contracts.UnigramQuickReply.slot(field.key) > 0
                            ? UnigramQuickReplies.key(premiumAccount, field.key) : UnigramPremiumSettings.key(premiumAccount), nativeValue(field, entry.getValue()));
                }
                else if ("ghost".equals(field.source)) {
                    ghostAccount = account();
                    ghost.put(UnigramGhostSettings.key(ghostAccount), nativeValue(field, entry.getValue()));
                }
                else ("general".equals(field.source) ? general : "chats".equals(field.source) ? chats : translation)
                        .put(field.key, nativeValue(field, entry.getValue()));
            }
            for (Map.Entry<String, Object> entry : secrets.entrySet()) {
                UnigramSettingsSync.Field field = UnigramSettingsSync.resolveBinding("translator", entry.getKey());
                if (entry.getValue() != null && !"".equals(entry.getValue())) nativeValue(field, entry.getValue());
                translation.put("migrated_" + entry.getKey(), true);
                translation.put(entry.getKey(), null);
            }
            journal.prepareWrite();
            for (Map.Entry<String, Object> entry : secrets.entrySet()) {
                try { UnigramSecretStore.put(ApplicationLoader.applicationContext,
                        "translation_nagram_" + entry.getKey().toLowerCase(Locale.ROOT), (String) entry.getValue()); }
                catch (UnigramSecretStore.StoreException e) { throw failed(); }
            }
            if (!translation.isEmpty()) translation.put("revision", ConfigItem.preferences().getLong("revision", 0) + 1);
            writePreferences("nx-general-v1", general);
            writePreferences("nx-chats-v1", chats);
            writePreferences("nx_nagram_translation", translation);
            writePreferences(UnigramGhostSettings.PREFERENCES, ghost);
            writePreferences(UnigramPremiumSettings.PREFERENCES, premium);
            changed.put("nx-general-v1", new HashSet<>(general.keySet()));
            changed.put("nx-chats-v1", new HashSet<>(chats.keySet()));
            changed.put("nx_nagram_translation", new HashSet<>(translation.keySet()));
            changed.put(UnigramGhostSettings.PREFERENCES, new HashSet<>(ghost.keySet()));
            changed.put(UnigramPremiumSettings.PREFERENCES, new HashSet<>(premium.keySet()));
        }
        @Override public void publish() {
            SharedPreferences.OnSharedPreferenceChangeListener excluded = UnigramServerSync.importListenerToSkip();
            org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> {
                for (Map.Entry<String, Set<String>> entry : changed.entrySet()) {
                    SharedPreferences preferences = preferences(entry.getKey());
                    if (preferences instanceof UnigramEncryptedPreferences) ((UnigramEncryptedPreferences) preferences).publishChanges(entry.getValue(), excluded);
                }
                if (!changed.getOrDefault("nx_nagram_translation", Collections.emptySet()).isEmpty()) {
                    org.unigram.android.translation.UnigramTranslationBridge.settingsChanged();
                }
                if (!changed.getOrDefault(UnigramGhostSettings.PREFERENCES, Collections.emptySet()).isEmpty()) UnigramGhostSettings.applied(ghostAccount);
                if (!changed.getOrDefault(UnigramPremiumSettings.PREFERENCES, Collections.emptySet()).isEmpty()) UnigramPremiumSettings.applied(premiumAccount);
                Set<String> general = changed.getOrDefault("nx-general-v1", Collections.emptySet());
                if (general.contains("NameOrder")) LocaleController.nameDisplayOrder = UnigramGeneralSettings.integer("NameOrder") == 0 ? 2 : 1;
                for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
                    if (!UserConfig.getInstance(slot).isClientActivated()) continue;
                    if (general.contains("SortByUnread")) MessagesController.getInstance(slot).sortDialogs(null);
                    if (general.contains("IgnoreUnreadCount")) MessagesStorage.getInstance(slot).updateMutedDialogsFiltersCounters();
                    NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.dialogsNeedReload);
                }
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.reloadInterface);
            });
        }
    }

    private static IOException failed() { return new IOException("Settings transfer could not be completed"); }
}
