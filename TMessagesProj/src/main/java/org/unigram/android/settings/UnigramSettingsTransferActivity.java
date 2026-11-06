package org.unigram.android.settings;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.widget.LinearLayout;

import org.unigram.shared.contracts.UnigramSettingsFile;
import org.unigram.shared.contracts.UnigramSettingsSync;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class UnigramSettingsTransferActivity extends UnigramSettingsFragment {
    private static final int EXPORT = -1, IMPORT = -2, APPLY = -3, CANCEL_PREVIEW = -4, SERVER = -5, BOT = -6;
    private static final int PICK_EXPORT = 2301, PICK_IMPORT = 2302;
    private static final int METHOD = -7, QUICK_REPLIES = -8, FOLDERS = -9;
    private static final String[] CATEGORIES = {"appearance", "chats", "messages", "translation", "history", "ghost", "premium", "network", "resources", "apiKeys"};
    private final String category;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean PROCESSING = new AtomicBoolean();
    private final Map<Integer, String> fields = new HashMap<>();
    private final Map<Integer, UnigramSettingsFile.Change> changes = new HashMap<>();
    private final Set<String> approved = new HashSet<>();
    private UnigramSettingsFile.Preview preview;
    private Runnable importPreparing, importApplied, importClosed;
    private boolean busy;
    private long generation;

    public UnigramSettingsTransferActivity() { this(null); }
    private UnigramSettingsTransferActivity(String category) { this.category = category; }
    public static UnigramSettingsTransferActivity forImport(int slot, UnigramSettingsFile.Document document) throws java.io.IOException {
        return forImport(slot, document, null, null, null);
    }
    public static UnigramSettingsTransferActivity forImport(int slot, UnigramSettingsFile.Document document, Runnable preparing, Runnable applied, Runnable closed) throws java.io.IOException {
        UnigramSettingsTransferActivity result = new UnigramSettingsTransferActivity();
        result.importPreparing = preparing; result.importApplied = applied; result.importClosed = closed;
        result.currentAccount = slot;
        result.preview = UnigramSettingsTransfer.preview(slot, document, java.util.Collections.emptySet());
        for (UnigramSettingsFile.Change change : result.preview.changes) if (change.group == UnigramSettingsFile.Group.PREFERENCES) result.approved.add(change.id);
        return result;
    }
    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }

    @Override protected CharSequence getTitle() {
        return category == null ? label("Перенос настроек", "Settings transfer") : categoryTitle(category);
    }

    private static String categoryTitle(String id) {
        switch (id) {
            case "appearance": return label("Интерфейс", "Appearance");
            case "chats": return label("Список чатов", "Chat list");
            case "messages": return label("Сообщения", "Messages");
            case "translation": return label("Переводчик и AI", "Translator and AI");
            case "history": return label("Настройки истории", "History preferences");
            case "ghost": return UnigramGhostSettings.title();
            case "premium": return UnigramPremiumSettings.title();
            case "network": return label("Сеть", "Network");
            case "resources": return label("Локальные ресурсы", "Local resources");
            default: return label("API-ключи", "API keys");
        }
    }

    private static String categorySelection(String category, UnigramSettingsSync.Selection selection) {
        int selected = 0, total = 0;
        for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) {
            if (!field.category.equals(category) || !UnigramSettingsTransfer.transferable(field)) continue;
            if (quickReply(field) || org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key) && field.source.equals("premium")) continue;
            total++;
            if (UnigramSettingsTransfer.selected(field, selection)) selected++;
        }
        if ("premium".equals(category)) {
            total += 2;
            if (quickRepliesSelected(selection)) selected++;
            if (groupSelected(folderFields(), selection)) selected++;
        }
        return selected + label(" из ", " of ") + total;
    }

    private static boolean quickReply(UnigramSettingsSync.Field field) {
        return field.source.equals("premium") && org.unigram.shared.contracts.UnigramQuickReply.slot(field.key) > 0;
    }

    private static ArrayList<String> quickReplyFields() {
        ArrayList<String> result = new ArrayList<>();
        for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) if (quickReply(field)) result.add(field.id);
        return result;
    }

    private static boolean quickRepliesSelected(UnigramSettingsSync.Selection selection) {
        return groupSelected(quickReplyFields(), selection);
    }

    private static ArrayList<String> folderFields() {
        ArrayList<String> result = new ArrayList<>();
        for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) if (field.source.equals("premium")
                && org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key)) result.add(field.id);
        return result;
    }

    private static boolean groupSelected(ArrayList<String> fields, UnigramSettingsSync.Selection selection) {
        for (String id : fields) if (UnigramSettingsTransfer.selected(UnigramSettingsSync.find(id), selection)) return true;
        return false;
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        fields.clear(); changes.clear();
        if (busy) { items.add(UItem.asShadow(label("Обработка файла…", "Processing file…"))); return; }
        if (preview != null) {
            items.add(UItem.asHeader(label("Предпросмотр изменений", "Preview changes")));
            int id = 1000;
            for (UnigramSettingsFile.Change change : preview.changes) {
                UnigramSettingsSync.Field field = UnigramSettingsSync.find(change.id);
                boolean staged = change.group == UnigramSettingsFile.Group.NETWORK || change.group == UnigramSettingsFile.Group.RESOURCES;
                String value = field.secret ? label("Заменить выбранный ключ", "Replace selected key")
                        : abbreviated(UnigramSettingsTransfer.display(field, change.before)) + " → " + abbreviated(UnigramSettingsTransfer.display(field, change.after));
                if (staged) {
                    items.add(UItem.asShadow(UnigramSettingsTransfer.title(field) + ": " + label(
                            "нужно отдельное применение сети или сопоставление папки", "requires separate network approval or folder mapping")));
                } else {
                    changes.put(id, change);
                    items.add(UnigramGeneralSettingsCell.Factory.check(id++, UnigramSettingsTransfer.title(field) + "\n" + value).setChecked(approved.contains(change.id)));
                }
            }
            for (Map.Entry<String, UnigramSettingsSync.Decision> skipped : preview.skipped.entrySet()) {
                items.add(UItem.asShadow(UnigramSettingsTransfer.title(UnigramSettingsSync.find(skipped.getKey())) + ": " + skippedReason(skipped.getValue())));
            }
            if (preview.changes.isEmpty()) items.add(UItem.asShadow(label("Изменений для применения нет", "No changes to apply")));
            items.add(UnigramGeneralSettingsCell.Factory.button(APPLY, label("Применить выбранные изменения", "Apply selected changes")));
            items.add(UnigramGeneralSettingsCell.Factory.button(CANCEL_PREVIEW, label("Отменить импорт", "Cancel import")));
            items.add(UItem.asShadow(label("Общие настройки изменятся для всех аккаунтов на этом устройстве. API-ключи заменяются только по отдельному выбору выше.",
                    "Common settings affect all accounts on this device. API keys are replaced only when individually selected above.")));
            return;
        }
        final UnigramSettingsSync.Selection selection;
        try { selection = UnigramSettingsTransfer.selection(); }
        catch (RuntimeException unavailable) {
            items.add(UItem.asShadow(label("Настройки переноса недоступны: проверьте защищённое хранилище", "Transfer preferences unavailable: check secure storage")));
            return;
        }
        if (category == null) {
            boolean server = UnigramCloudSyncSettings.backend(currentAccount) == UnigramCloudSyncSettings.Backend.SERVER;
            items.add(UnigramGeneralSettingsCell.Factory.button(METHOD, label("Способ синхронизации", "Sync method"),
                    UnigramCloudSyncSettings.backendTitle(currentAccount)));
            items.add(UnigramGeneralSettingsCell.Factory.button(server ? SERVER : BOT,
                    server ? label("Настройки сервера", "Server settings") : label("Настройки бота", "Bot settings")));
            items.add(UnigramGeneralSettingsCell.Factory.button(EXPORT, R.drawable.msg_shareout, label("Экспорт в зашифрованный файл", "Export encrypted file")));
            items.add(UnigramGeneralSettingsCell.Factory.button(IMPORT, R.drawable.msg_download, label("Импорт из файла", "Import file")));
            items.add(UItem.asHeader(label("Выбор настроек", "Choose settings")));
            for (int i = 0; i < CATEGORIES.length; i++) {
                items.add(UnigramGeneralSettingsCell.Factory.button(i + 1, categoryTitle(CATEGORIES[i]), categorySelection(CATEGORIES[i], selection)));
            }
            items.add(UItem.asShadow(label("Сеть, ресурсы и каждый API-ключ выключены по умолчанию. Файл защищён отдельным паролем. Локальные настройки и данные входа не переносятся.",
                    "Network, resources and every API key are off by default. The file uses a separate password. Local settings and login data are excluded.")));
        } else {
            items.add(UItem.asShadow(label("Выберите, какие настройки синхронизировать между устройствами.",
                    "Choose which settings to sync between devices.")));
            if ("premium".equals(category)) {
                items.add(UnigramGeneralSettingsCell.Factory.check(QUICK_REPLIES, label("Быстрые ответы", "Quick replies"))
                        .setChecked(quickRepliesSelected(selection)));
                items.add(UItem.asShadow(label("Синхронизирует названия и тексты всех быстрых ответов.",
                        "Syncs the titles and text of all quick replies.")));
                items.add(UnigramGeneralSettingsCell.Factory.check(FOLDERS, label("Папки, закрепления и теги чатов", "Folders, pins and chat tags"))
                        .setChecked(groupSelected(folderFields(), selection)));
            }
            int id = 10;
            for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) {
                if (!field.category.equals(category) || !UnigramSettingsTransfer.transferable(field)) continue;
                if (quickReply(field) || field.source.equals("premium") && org.unigram.shared.contracts.UnigramLocalFolders.owns(field.key)) continue;
                fields.put(id, field.id);
                items.add(UnigramGeneralSettingsCell.Factory.check(id++, UnigramSettingsTransfer.selectionTitle(field))
                        .setChecked(UnigramSettingsTransfer.selected(field, selection)));
            }
            if ("apiKeys".equals(category)) items.add(UItem.asShadow(label("Включите каждый нужный ключ отдельно. Остальные ключи останутся выключены.",
                    "Select each required key individually. Other keys stay off.")));
        }
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (busy || getParentActivity() == null) return;
        if (item.id == METHOD) { chooseMethod(); return; }
        if (item.id == SERVER) { presentFragment(new UnigramServerSyncActivity()); return; }
        if (item.id == BOT) { presentFragment(new UnigramBotSyncActivity()); return; }
        if (preview != null) {
            UnigramSettingsFile.Change change = changes.get(item.id);
            if (change != null) {
                if (!approved.remove(change.id)) approved.add(change.id);
                refresh();
            } else if (item.id == CANCEL_PREVIEW) { endImport(); preview = null; approved.clear(); refresh(); }
            else if (item.id == APPLY) apply();
            return;
        }
        if (category != null) {
            if (item.id == QUICK_REPLIES) {
                try { UnigramSettingsTransfer.setSelected(quickReplyFields(), !item.checked); refresh(); }
                catch (Exception failure) { error(); }
            } else if (item.id == FOLDERS) {
                try { UnigramSettingsTransfer.setSelected(folderFields(), !item.checked); refresh(); }
                catch (Exception failure) { error(); }
            } else if (fields.containsKey(item.id)) {
                try {
                    UnigramSettingsTransfer.setSelected(fields.get(item.id), !item.checked);
                    if (view instanceof UnigramGeneralSettingsCell) ((UnigramGeneralSettingsCell) view).setChecked(!item.checked);
                    refresh();
                } catch (Exception failure) { error(); }
            }
        } else if (item.id == EXPORT || item.id == IMPORT) {
            Intent intent = new Intent(item.id == EXPORT ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream");
            if (item.id == EXPORT) intent.putExtra(Intent.EXTRA_TITLE, "Unigram-settings.nxsettings");
            else intent.setType("*/*");
            try { startActivityForResult(intent, item.id == EXPORT ? PICK_EXPORT : PICK_IMPORT); }
            catch (RuntimeException failure) { error(); }
        } else if (item.id >= 1 && item.id <= CATEGORIES.length) presentFragment(new UnigramSettingsTransferActivity(CATEGORIES[item.id - 1]));
    }

    private void chooseMethod() {
        showDialog(new UnigramSettingsChoiceDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(label("Способ синхронизации", "Sync method"))
                .setItems(new CharSequence[]{label("Бот Telegram (по умолчанию)", "Telegram bot (default)"),
                        label("Свой сервер", "Own server")}, (dialog, which) -> {
                    busy = true;
                    final long token = generation;
                    UnigramCloudSyncSettings.select(currentAccount, which == 0 ? UnigramCloudSyncSettings.Backend.BOT : UnigramCloudSyncSettings.Backend.SERVER,
                            success -> {
                                if (generation != token || getParentActivity() == null) return;
                                busy = false;
                                if (success) refresh(); else message(label("Не удалось сохранить способ синхронизации", "Could not save sync method"));
                            });
                }).create());
    }

    @Override public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if ((requestCode == PICK_EXPORT || requestCode == PICK_IMPORT) && resultCode == Activity.RESULT_OK
                && data != null && data.getData() != null && !busy) password(requestCode == PICK_EXPORT, data.getData());
    }

    private void password(boolean exporting, Uri uri) {
        if (getParentActivity() == null) return;
        LinearLayout layout = new LinearLayout(getParentActivity());
        layout.setOrientation(LinearLayout.VERTICAL);
        EditTextBoldCursor input = passwordField(layout, label("Пароль файла", "File password"));
        EditTextBoldCursor confirmation = exporting ? passwordField(layout, label("Повторите пароль", "Confirm password")) : null;
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(exporting ? label("Экспорт настроек", "Export settings") : label("Импорт настроек", "Import settings"))
                .setMessage(label("Используйте отдельный пароль файла. Сохраните его: восстановить забытый пароль нельзя.",
                        "Use a separate file password. Keep it safe: a forgotten password cannot be recovered."))
                .setView(layout).setPositiveButton(label("Продолжить", "Continue"), null)
                .setNegativeButton(label("Отмена", "Cancel"), null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            char[] password = new char[input.length()];
            input.getText().getChars(0, password.length, password, 0);
            if (password.length == 0 || password.length > 1024 || confirmation != null
                    && !android.text.TextUtils.equals(input.getText(), confirmation.getText())) {
                Arrays.fill(password, '\0'); input.setError(label("Проверьте пароль", "Check the password")); return;
            }
            input.setText(""); if (confirmation != null) confirmation.setText(""); dialog.dismiss();
            process(exporting, uri, password);
        });
    }

    private EditTextBoldCursor passwordField(LinearLayout layout, String hint) {
        EditTextBoldCursor input = new EditTextBoldCursor(getParentActivity());
        input.setTextSize(18); input.setSingleLine(true); input.setHint(hint);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        layout.addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 8, 24, 8));
        return input;
    }

    private void process(boolean exporting, Uri uri, char[] password) {
        if (!PROCESSING.compareAndSet(false, true)) {
            Arrays.fill(password, '\0'); message(label("Дождитесь обработки текущего файла", "Wait for the current file to finish")); return;
        }
        final UnigramSettingsFile.Document snapshot;
        try { snapshot = exporting ? UnigramSettingsTransfer.snapshot(currentAccount) : null; }
        catch (Exception failure) { PROCESSING.set(false); Arrays.fill(password, '\0'); error(); return; }
        busy = true; refresh(); final long token = generation;
        WORKER.execute(() -> {
            UnigramSettingsFile.Document imported = null;
            boolean success = false;
            try {
                if (exporting) {
                    byte[] file = UnigramSettingsFile.exportEncrypted(snapshot, password);
                    try (OutputStream output = ApplicationLoader.applicationContext.getContentResolver().openOutputStream(uri, "wt")) {
                        if (output == null) throw new java.io.IOException();
                        output.write(file); output.flush();
                    } finally { Arrays.fill(file, (byte) 0); }
                } else {
                    try (InputStream input = ApplicationLoader.applicationContext.getContentResolver().openInputStream(uri)) {
                        imported = UnigramSettingsFile.importEncrypted(input, password);
                    }
                }
                success = true;
            } catch (Exception | LinkageError failure) { }
            finally { Arrays.fill(password, '\0'); PROCESSING.set(false); }
            final UnigramSettingsFile.Document result = imported;
            final boolean completed = success;
            AndroidUtilities.runOnUIThread(() -> {
                if (generation != token || getParentActivity() == null) return;
                busy = false; refresh();
                if (!completed) error();
                else if (exporting) message(label("Зашифрованный файл сохранён", "Encrypted file saved"));
                else mode(result);
            });
        });
    }

    private void mode(UnigramSettingsFile.Document document) {
        showDialog(new UnigramSettingsChoiceDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(label("Режим импорта", "Import mode"))
                .setItems(new CharSequence[]{label("Объединить выбранные поля", "Merge selected fields"),
                        label("Заменить выбранные категории", "Replace selected categories")}, (dialog, which) -> {
                    try {
                        Set<String> replace = new HashSet<>();
                        if (which == 1) {
                            UnigramSettingsSync.Selection selection = UnigramSettingsTransfer.selection();
                            for (UnigramSettingsSync.Field field : UnigramSettingsSync.fields()) {
                                if (!field.secret && !"network".equals(field.category) && !"resources".equals(field.category)
                                        && UnigramSettingsSync.evaluate(field.id, UnigramSettingsSync.Platform.ANDROID, UnigramSettingsSync.Operation.IMPORT, true, false, false,
                                            selection.categories.getOrDefault(field.category, UnigramSettingsSync.Direction.INHERIT),
                                            selection.fields.getOrDefault(field.id, UnigramSettingsSync.Direction.INHERIT)) == UnigramSettingsSync.Decision.ALLOW) replace.add(field.category);
                            }
                        }
                        preview = UnigramSettingsTransfer.preview(currentAccount, document, replace);
                        approved.clear();
                        for (UnigramSettingsFile.Change change : preview.changes) if (change.group == UnigramSettingsFile.Group.PREFERENCES) approved.add(change.id);
                        refresh();
                    } catch (Exception failure) { error(); }
                }).create());
    }

    private void apply() {
        if (approved.isEmpty()) { message(label("Выберите изменения для применения", "Select changes to apply")); return; }
        try {
            synchronized (UnigramSettingsTransfer.WRITER_LOCK) {
                if (importPreparing != null) importPreparing.run();
                UnigramSettingsTransfer.apply(currentAccount, preview, new HashSet<>(approved));
                if (importApplied != null) importApplied.run();
            }
            endImport(); preview = null; approved.clear(); refresh();
            message(label("Настройки применены. Некоторые изменения интерфейса могут потребовать перезапуска Unigram.",
                    "Settings applied. Some interface changes may require restarting Unigram."));
        } catch (Exception failure) { error(); }
    }

    private static String abbreviated(String value) { return value.length() <= 160 ? value : value.substring(0, 160) + "…"; }
    private static String skippedReason(UnigramSettingsSync.Decision reason) {
        if (reason == UnigramSettingsSync.Decision.UNSUPPORTED_PLATFORM) return label("нет на этой платформе", "unavailable on this platform");
        if (reason == UnigramSettingsSync.Decision.NEVER_TRANSFER) return label("локальная настройка", "local preference");
        return label("импорт отключён в настройках переноса", "import disabled in transfer preferences");
    }
    private void endImport() { Runnable closed = importClosed; importClosed = null; importPreparing = null; importApplied = null; if (closed != null) closed.run(); }
    private void refresh() { if (listView != null && listView.adapter != null) listView.adapter.update(true); }
    private void message(String text) {
        if (getParentActivity() != null) showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(getTitle()).setMessage(text).setPositiveButton(label("OK", "OK"), null).create());
    }
    private void error() { message(label("Операция не завершена. Проверьте пароль, аккаунт, файл и доступ к защищённому хранилищу. После ошибки применения повторите запуск Unigram для восстановления.",
            "The operation did not complete. Check the password, account, file and secure storage. Restart Unigram after an apply error to complete recovery.")); }
    @Override public void onFragmentDestroy() { ++generation; endImport(); preview = null; approved.clear(); super.onFragmentDestroy(); }
    @Override public void onResume() { super.onResume(); refresh(); }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
