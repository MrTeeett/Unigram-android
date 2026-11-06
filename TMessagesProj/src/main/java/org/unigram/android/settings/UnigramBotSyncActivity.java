package org.unigram.android.settings;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.text.DateFormat;

public final class UnigramBotSyncActivity extends UniversalFragment {
    private static final int PASSWORD = 1, SEND = 2, RECEIVE = 3, AUTOMATIC = 4, DELETE = 5, FORGET = 6, CANCEL = 7, AUTO_RECEIVE = 8, INTERVAL = 9;
    private UnigramBotSync.Operation operation;
    private boolean busy;
    private long generation;
    private String status = "ready";
    private final Runnable statusListener = () -> { if (!busy) { status = UnigramBotSync.status(currentAccount); refresh(); } };

    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
    private static boolean backgroundRestricted() {
        if (Build.VERSION.SDK_INT < 28) return false;
        ActivityManager manager = (ActivityManager)ApplicationLoader.applicationContext.getSystemService(Context.ACTIVITY_SERVICE);
        return manager != null && manager.isBackgroundRestricted();
    }
    @Override protected CharSequence getTitle() { return label("Синхронизация через бота", "Sync through a bot"); }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asShadow(label(
                "Зашифрованная копия выбранных настроек в @NextAloneBot, как в NagramX. Укажите одинаковый отдельный пароль на всех устройствах. Бот получает только шифротекст; пароль хранится в защищённом хранилище этого устройства.",
                "An encrypted copy of selected settings in @NextAloneBot, as in NagramX. Use the same separate password on every device. The bot receives only ciphertext; the password stays in this device's secure storage.")));
        items.add(UItem.asShadow(statusText(status)));
        if (UnigramBotSync.automaticEnabled(currentAccount) && UnigramSyncJobService.backgroundUnavailable())
            items.add(UItem.asShadow(label("Android не смог запланировать фоновую проверку. Обмен при открытом Unigram доступен; попробуйте изменить интервал или открыть Unigram позже.",
                    "Android could not schedule a background check. Sync while Unigram is open remains available; try changing the interval or opening Unigram later.")));
        if (UnigramBotSync.automaticEnabled(currentAccount) && backgroundRestricted())
            items.add(UItem.asShadow(label("В системных настройках Android запрещена работа Unigram в фоне. Фоновые проверки не выполняются; обмен при открытом Unigram доступен. Для фоновой проверки разрешите работу в фоне в настройках приложения Android.",
                    "Android's system settings restrict Unigram's background work. Background checks cannot run; sync while Unigram is open remains available. Allow background work in Android's app settings to enable background checks.")));
        long checked = UnigramBotSync.lastCheck(currentAccount);
        items.add(UItem.asShadow(label("Последняя проверка: ", "Last check: ")
                + (checked == 0 ? label("ещё не выполнялась", "not checked yet") : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(checked)))));
        if (busy) { items.add(UnigramGeneralSettingsCell.Factory.button(CANCEL, label("Отменить операцию", "Cancel operation"))); return; }
        items.add(UnigramGeneralSettingsCell.Factory.button(PASSWORD, label("Настроить пароль синхронизации", "Set up sync password"),
                UnigramBotSync.configured(currentAccount) ? label("Сохранён на устройстве", "Saved on this device") : label("Не настроен", "Not configured")));
        items.add(UnigramGeneralSettingsCell.Factory.button(SEND, label("Отправить настройки боту", "Send settings to bot")));
        items.add(UnigramGeneralSettingsCell.Factory.button(RECEIVE, label("Восстановить настройки из бота", "Restore settings from bot")));
        items.add(UnigramGeneralSettingsCell.Factory.check(AUTOMATIC, label("Автосохранение изменений в боте", "Automatically save changes to bot")).setChecked(UnigramBotSync.enabled(currentAccount)));
        items.add(UnigramGeneralSettingsCell.Factory.check(AUTO_RECEIVE, label("Автоматически получать изменения", "Automatically receive changes")).setChecked(UnigramBotSync.receiveEnabled(currentAccount)));
        items.add(UnigramGeneralSettingsCell.Factory.button(INTERVAL, label("Интервал фоновой проверки", "Background check interval"),
                UnigramBotSync.intervalMinutes(currentAccount) + label(" мин", " min")));
        items.add(UItem.asShadow(label(
                "Изменения отправляются после редактирования, пока Unigram открыт. Получение — при открытии и через выбранный интервал, также в фоне. Android может отложить проверку во время сна или при низком заряде. Интервал настраивается отдельно на каждом устройстве. При конфликте потребуется ручное восстановление. Выбор настроек — в «Перенос настроек»; API-ключи, сеть и ресурсы принимаются только через ручной предпросмотр. Данные входа и локальные пароли не переносятся.",
                "Changes are uploaded after editing while Unigram is open. Receiving runs on opening and at the chosen interval, including in the background. Android may defer checks during sleep or with a low battery. Each device has its own interval. Conflicts require manual restore. Choose settings to sync in Settings transfer; API keys, network and resources are received only through a manual preview. Login data and local passcodes are excluded.")));
        items.add(UnigramGeneralSettingsCell.Factory.button(DELETE, label("Удалить копию из бота", "Delete copy from bot")));
        items.add(UnigramGeneralSettingsCell.Factory.button(FORGET, label("Забыть пароль на этом устройстве", "Forget password on this device")));
    }

    static String statusText(String status) {
        if (status.startsWith("uploading:")) return label("Отправка зашифрованной копии: ", "Sending encrypted copy: ") + status.substring(10);
        switch (status) {
            case "ready": return label("Готово к настройке", "Ready to set up");
            case "reading": return label("Проверка копии в боте…", "Checking bot copy…");
            case "cleaning": return label("Подготовка облачного хранилища…", "Preparing cloud storage…");
            case "up_to_date": return label("Выбранные настройки не изменились", "Selected settings have not changed");
            case "decrypting": return label("Проверка пароля и расшифровка…", "Checking password and decrypting…");
            case "encrypting": return label("Шифрование выбранных настроек…", "Encrypting selected settings…");
            case "configured": return label("Пароль проверен и сохранён только на этом устройстве", "Password checked and saved only on this device");
            case "saved": return label("Зашифрованная копия сохранена в боте", "Encrypted copy saved in bot");
            case "received": return label("Копия расшифрована. Проверьте изменения перед применением", "Copy decrypted. Review changes before applying");
            case "deleted": return label("Копия Unigram удалена из бота", "Unigram copy deleted from bot");
            case "forgotten": return label("Локальный пароль удалён, автообмен выключен", "Local password removed; automatic sync is off");
            case "automatic_on": return label("Копия сохранена, автосохранение включено", "Copy saved; auto-save is on");
            case "synced": return label("Изменения настроек получены автоматически", "Settings changes received automatically");
            case "receive_on": return label("Автоматическое получение включено", "Automatic receiving is on");
            case "receive_off": return label("Автоматическое получение выключено", "Automatic receiving is off");
            case "review_required": return label("Настройки изменились на обоих устройствах. Нажмите «Восстановить» и проверьте изменения или отправьте свою копию вручную", "Settings changed on both devices. Tap Restore and review the changes, or send your copy manually");
            case "automatic_off": return label("Автосохранение выключено", "Auto-save is off");
            case "saved_auto_failed": return label("Копия сохранена, но включить автосохранение не удалось", "Copy saved, but auto-save could not be enabled");
            case "password_required": return label("Сначала настройте отдельный пароль длиной от 8 символов", "First set up a separate password of at least 8 characters");
            case "decrypt_failed": return label("Пароль не подходит, копия повреждена или принадлежит другому аккаунту. Настройки не изменены", "Wrong password, damaged copy or another account. Settings were not changed");
            case "encrypt_failed": return label("Не удалось зашифровать копию. Отправка остановлена", "Could not encrypt the copy. Upload stopped");
            case "too_large": return label("Копия превышает лимит 225 КБ. Уменьшите число выбранных полей", "Copy exceeds the 225 KB limit. Select fewer fields");
            case "empty": return label("В боте пока нет копии Unigram", "There is no Unigram copy in the bot yet");
            case "cloud_changed": return label("Другое устройство обновило копию. Повторите операцию", "Another device updated the copy. Try again");
            case "paused": return label("Операция отменена", "Operation cancelled");
            case "busy": return label("Дождитесь текущей операции синхронизации через бота", "Wait for the current bot sync operation");
            case "timeout": return label("Истекло время ожидания Telegram. Проверьте подключение и повторите операцию", "Telegram timed out. Check your connection and try again");
            case "flood_wait": return label("Telegram временно ограничил запросы. Повторите позже", "Telegram temporarily limited requests. Try later");
            case "test_backend": return label("Этот бот доступен только в обычной сети Telegram", "This bot is available only on the production Telegram network");
            case "bot_unavailable": return label("Не удалось подтвердить бота @NextAloneBot", "Could not verify @NextAloneBot");
            case "secure_store_failed": return label("Недоступно защищённое хранилище устройства", "Device secure storage is unavailable");
            case "invalid_data": return label("Бот вернул повреждённую или неполную копию. Повторите операцию", "The bot returned a damaged or incomplete copy. Try again");
            default: return label("Не удалось выполнить запрос к боту. Проверьте подключение и повторите операцию", "Bot request failed. Check your connection and try again");
        }
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (getParentActivity() == null) return;
        if (item.id == CANCEL) { if (operation != null) operation.cancel(); return; }
        if (busy) return;
        if (item.id == PASSWORD) password();
        else if (item.id == SEND) confirm(label("Выбранные локальные настройки заменят копию Unigram в боте. Устройства с автополучением применят обычные настройки автоматически; остальные — через ручное восстановление.",
                "Selected local settings will replace the Unigram copy in the bot. Devices with automatic receiving apply ordinary settings automatically; others use manual restore."), () -> run(SEND, null));
        else if (item.id == RECEIVE) run(RECEIVE, null);
        else if (item.id == AUTOMATIC) run(AUTOMATIC, null);
        else if (item.id == AUTO_RECEIVE) {
            if (UnigramBotSync.receiveEnabled(currentAccount)) run(AUTO_RECEIVE, null);
            else confirm(label("Выбранные обычные настройки будут применяться автоматически, в том числе в фоне. API-ключи, сеть и ресурсы требуют ручного предпросмотра.",
                    "Selected ordinary settings will apply automatically, including in the background. API keys, network and resources require a manual preview."), () -> run(AUTO_RECEIVE, null));
        } else if (item.id == INTERVAL) interval();
        else if (item.id == DELETE) confirm(label("Удалить зашифрованную копию Unigram из бота? Настройки устройств сохранятся. Отключите автосохранение на остальных устройствах, чтобы они не создали копию снова.",
                "Delete the encrypted Unigram copy from the bot? Device settings are retained. Turn off auto-save on other devices to prevent recreating the copy."), () -> run(DELETE, null));
        else if (item.id == FORGET) confirm(label("Удалить сохранённый пароль и выключить автоотправку и автополучение на этом устройстве? Копия в боте сохранится.",
                "Remove the saved password and turn off automatic sending and receiving on this device? The bot copy is retained."), () -> UnigramBotSync.forget(currentAccount, result -> { status = result.message; refresh(); }));
    }

    private void confirm(String text, Runnable action) {
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(getTitle()).setMessage(text)
                .setPositiveButton(label("Продолжить", "Continue"), (dialog, which) -> action.run())
                .setNegativeButton(label("Отмена", "Cancel"), null).create());
    }

    private void interval() {
        LinearLayout layout = new LinearLayout(getParentActivity()); layout.setOrientation(LinearLayout.VERTICAL);
        EditTextBoldCursor input = passwordField(layout, label("Минуты: 15–1440", "Minutes: 15–1440"));
        input.setInputType(InputType.TYPE_CLASS_NUMBER); input.setTransformationMethod(null);
        input.setText(String.valueOf(UnigramBotSync.intervalMinutes(currentAccount)));
        input.setSelection(input.length());
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(label("Интервал фоновой проверки", "Background check interval"))
                .setMessage(label("От 15 минут до суток. По умолчанию — 30 минут. Во время сна Android может выполнить проверку позже.",
                        "From 15 minutes to one day. Default: 30 minutes. Android may check later during sleep."))
                .setView(layout).setPositiveButton(label("Сохранить", "Save"), null)
                .setNegativeButton(label("Отмена", "Cancel"), null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int minutes;
            try { minutes = Integer.parseInt(input.getText().toString()); } catch (RuntimeException invalid) { minutes = 0; }
            if (minutes < 15 || minutes > 1440) { input.setError(label("Введите число от 15 до 1440", "Enter a number from 15 to 1440")); return; }
            if (!UnigramBotSync.setInterval(currentAccount, minutes)) { status = "secure_store_failed"; refresh(); return; }
            dialog.dismiss(); refresh();
        });
    }

    private void password() {
        LinearLayout layout = new LinearLayout(getParentActivity()); layout.setOrientation(LinearLayout.VERTICAL);
        EditTextBoldCursor input = passwordField(layout, label("Пароль синхронизации", "Sync password"));
        EditTextBoldCursor confirmation = passwordField(layout, label("Повторите пароль", "Confirm password"));
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(getTitle())
                .setMessage(label("Используйте один отдельный пароль длиной от 8 символов на всех устройствах. Если копия уже есть, пароль будет проверен. Забытый пароль восстановить нельзя.",
                        "Use the same separate password of at least 8 characters on all devices. An existing copy will be checked with it. A forgotten password cannot be recovered."))
                .setView(layout).setPositiveButton(label("Сохранить пароль", "Save password"), null)
                .setNegativeButton(label("Отмена", "Cancel"), null).create();
        showDialog(dialog, d -> { input.setText(""); confirmation.setText(""); });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            char[] value = new char[input.length()]; input.getText().getChars(0, value.length, value, 0);
            if (value.length < 8 || value.length > 1024 || !input.getText().toString().contentEquals(confirmation.getText())) {
                Arrays.fill(value, '\0'); input.setError(label("Пароли должны совпадать, от 8 символов", "Passwords must match and contain at least 8 characters")); return;
            }
            dialog.dismiss(); run(PASSWORD, value);
        });
    }

    private EditTextBoldCursor passwordField(LinearLayout layout, String hint) {
        EditTextBoldCursor input = new EditTextBoldCursor(getParentActivity());
        input.setTextSize(16); input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint)); input.setHint(hint);
        input.setSingleLine(true); input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        layout.addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 24, 0, 24, 0));
        return input;
    }

    private void run(int action, char[] password) {
        busy = true; status = "reading"; long token = ++generation; refresh();
        UnigramBotSync.Progress progress = (stage, current, total) -> {
            if (generation != token) return;
            status = total == 0 ? stage : stage + ":" + current + "/" + total; refresh();
        };
        UnigramBotSync.Callback done = result -> {
            if (generation != token || getParentActivity() == null) { if (result.reviewClosed != null) result.reviewClosed.run(); return; }
            operation = null; busy = false; status = result.message; refresh();
            if (result.document != null) {
                try {
                    if (!presentFragment(UnigramSettingsTransferActivity.forImport(currentAccount, result.document, result.prepareApply, result.applied, result.reviewClosed))) {
                        if (result.reviewClosed != null) result.reviewClosed.run();
                        status = "paused"; refresh();
                    }
                }
                catch (Exception unavailable) { if (result.reviewClosed != null) result.reviewClosed.run(); status = "invalid_data"; refresh(); }
            }
        };
        switch (action) {
            case PASSWORD: operation = UnigramBotSync.configure(currentAccount, password, progress, done); break;
            case SEND: operation = UnigramBotSync.send(currentAccount, progress, done); break;
            case RECEIVE: operation = UnigramBotSync.receive(currentAccount, progress, done); break;
            case DELETE: operation = UnigramBotSync.delete(currentAccount, progress, done); break;
            case AUTO_RECEIVE: operation = UnigramBotSync.setReceiveEnabled(currentAccount, !UnigramBotSync.receiveEnabled(currentAccount), progress, done); break;
            case AUTOMATIC: operation = UnigramBotSync.setEnabled(currentAccount, !UnigramBotSync.enabled(currentAccount), progress, done); break;
        }
    }

    private void refresh() { if (listView != null && listView.adapter != null) listView.adapter.update(true); }
    @Override public void onPause() { UnigramBotSync.removeStatusListener(statusListener); super.onPause(); if (operation != null) operation.cancel(); }
    @Override public void onFragmentDestroy() { UnigramBotSync.removeStatusListener(statusListener); ++generation; if (operation != null) operation.cancel(); operation = null; super.onFragmentDestroy(); }
    @Override public void onResume() { super.onResume(); UnigramBotSync.addStatusListener(statusListener); if (!busy) status = UnigramBotSync.status(currentAccount); refresh(); }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
