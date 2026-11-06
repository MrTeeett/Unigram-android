package org.unigram.android.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.text.DateFormat;
import java.util.Arrays;
import java.util.Date;

final class UnigramCloudSettingsDialog {
    private enum Action { SEND, RESTORE, DELETE, AUTOMATIC }
    private final BaseFragment parent;
    private final int account;
    private final UnigramCloudSyncSettings.Backend backend;
    private final Theme.ResourcesProvider resources;
    private final LinearLayout content;
    private final TextView syncButton, restoreButton, deleteButton, detailsButton, statusView;
    private final UnigramGeneralSettingsCell automatic;
    private final AlertDialog dialog;
    private final Runnable statusListener = () -> AndroidUtilities.runOnUIThread(this::refresh);
    private final SharedPreferences.OnSharedPreferenceChangeListener enabledListener =
            (preferences, key) -> AndroidUtilities.runOnUIThread(this::refresh);
    private UnigramBotSync.Operation operation;
    private AlertDialog childDialog;
    private String status = "";
    private boolean busy, disposed;
    private long generation;

    static void show(BaseFragment parent) {
        if (parent.getParentActivity() != null) new UnigramCloudSettingsDialog(parent).show();
    }

    private UnigramCloudSettingsDialog(BaseFragment parent) {
        this.parent = parent;
        account = parent.getCurrentAccount();
        backend = UnigramCloudSyncSettings.backend(account);
        resources = parent.getResourceProvider();
        Context context = parent.getParentActivity();
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, AndroidUtilities.dp(12));
        syncButton = button(label("Синхронизировать с облаком", "Sync with cloud"), true, false);
        restoreButton = button(label("Восстановить из облака", "Restore from cloud"), false, false);
        deleteButton = button(label("Очистить облачные данные", "Clear cloud data"), false, true);
        detailsButton = button(label("Детальные настройки синхронизации", "Detailed sync settings"), false, false);
        automatic = new UnigramGeneralSettingsCell(context, resources);
        content.addView(automatic, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 4));
        statusView = new TextView(context);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        statusView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, resources));
        content.addView(statusView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 21, 8, 21, 0));
        dialog = new AlertDialog.Builder(context, resources)
                .setTopImage(R.drawable.unigram_cloud, Theme.getColor(Theme.key_featuredStickers_addButton, resources))
                .setTitle(label("Облачные настройки", "Cloud settings"))
                .setMessage(backend == UnigramCloudSyncSettings.Backend.BOT
                        ? label("Сохраните выбранные настройки Unigram в облаке Telegram.", "Save your selected Unigram settings in Telegram's cloud.")
                        : label("Сохраните выбранные настройки Unigram на своём сервере.", "Save your selected Unigram settings on your server."))
                .setView(content).create();
        syncButton.setOnClickListener(view -> prepare(Action.SEND));
        restoreButton.setOnClickListener(view -> prepare(Action.RESTORE));
        deleteButton.setOnClickListener(view -> confirm(backend == UnigramCloudSyncSettings.Backend.SERVER ? label(
                "Очистить настройки Unigram и архивы удалённых сообщений этого профиля на сервере? Подключения устройств, локальные настройки и сообщения сохранятся. Автосинхронизация и обмен архивом будут выключены.",
                "Clear Unigram settings and deleted-message archives for this server profile? Device connections, local settings and messages are retained. Automatic settings and archive sync will be disabled.") : label(
                "Удалить облачную копию Unigram? Настройки устройств сохранятся. Отключите автосинхронизацию на других устройствах, чтобы они не создали копию снова.",
                "Delete the Unigram cloud copy? Device settings are retained. Turn off automatic sync on other devices to prevent recreating it."), () -> run(Action.DELETE)));
        automatic.setOnClickListener(view -> prepare(Action.AUTOMATIC));
        detailsButton.setOnClickListener(view -> {
            dialog.dismiss();
            parent.presentFragment(new UnigramSettingsTransferActivity());
        });
    }

    private static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }

    private TextView button(String text, boolean primary, boolean attention) {
        TextView view = new TextView(parent.getParentActivity());
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(AndroidUtilities.dp(48));
        view.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        int color = Theme.getColor(Theme.key_featuredStickers_addButton, resources);
        view.setTextColor(Theme.getColor(primary ? Theme.key_featuredStickers_buttonText
                : attention ? Theme.key_text_RedBold : Theme.key_dialogTextBlue2, resources));
        view.setBackground(primary
                ? Theme.createSimpleSelectorRoundRectDrawable(AndroidUtilities.dp(24), color, color)
                : Theme.getSelectorDrawable(false, resources));
        view.setFocusable(true);
        content.addView(view, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 4, 16, 4));
        return view;
    }

    private boolean autoEnabled() {
        return backend == UnigramCloudSyncSettings.Backend.BOT ? UnigramBotSync.enabled(account) : UnigramServerSync.enabled(account);
    }

    private void show() {
        UnigramBotSync.addStatusListener(statusListener);
        UnigramServerSync.addEnabledListener(enabledListener);
        if (parent.showDialog(dialog, dismissed -> dispose()) == null) {
            dispose();
            return;
        }
        refresh();
    }

    private void refresh() {
        if (disposed) return;
        syncButton.setEnabled(!busy);
        restoreButton.setEnabled(!busy);
        deleteButton.setEnabled(!busy);
        detailsButton.setEnabled(!busy);
        automatic.setData(label("Автосинхронизация", "Automatic sync"), label(
                "Сохранять изменения выбранных настроек в облаке автоматически.",
                "Automatically save changes to selected settings in the cloud."), null, autoEnabled(), true, false, !busy);
        automatic.setEnabled(!busy);
        long checked = backend == UnigramCloudSyncSettings.Backend.BOT ? UnigramBotSync.lastCheck(account) : 0;
        String time = checked == 0 ? label("ещё не выполнялась", "not checked yet")
                : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(checked));
        String message = status;
        if (message.isEmpty() && backend == UnigramCloudSyncSettings.Backend.BOT) message = UnigramBotSyncActivity.statusText(UnigramBotSync.status(account));
        statusView.setText(UnigramCloudSyncSettings.backendTitle(account) + "\n" + message
                + (backend == UnigramCloudSyncSettings.Backend.BOT ? "\n" + label("Последняя проверка: ", "Last check: ") + time : ""));
    }

    private void prepare(Action action) {
        if (busy || disposed) return;
        if (backend == UnigramCloudSyncSettings.Backend.BOT && !UnigramBotSync.configured(account)
                && (action != Action.AUTOMATIC || !autoEnabled())) {
            password(action);
        } else if (action == Action.SEND) {
            confirm(label("Выбранные локальные настройки заменят облачную копию Unigram.",
                    "Your selected local settings will replace the Unigram cloud copy."), () -> run(action));
        } else run(action);
    }

    private void run(Action action) {
        if (busy || disposed) return;
        if (action != Action.AUTOMATIC || autoEnabled()) {
            if (backend == UnigramCloudSyncSettings.Backend.BOT) runBot(action);
            else runServer(action);
            return;
        }
        busy = true;
        status = label("Подготовка синхронизации…", "Preparing sync…");
        final long token = ++generation;
        refresh();
        UnigramCloudSyncSettings.select(account, backend, success -> {
            if (disposed || generation != token) return;
            busy = false;
            if (!success) { status = label("Не удалось сохранить способ синхронизации", "Could not save sync method"); refresh(); return; }
            if (backend == UnigramCloudSyncSettings.Backend.BOT) runBot(action);
            else runServer(action);
        });
    }

    private void runBot(Action action) {
        busy = true;
        final long token = ++generation;
        UnigramBotSync.Progress progress = (stage, current, total) -> {
            if (disposed || generation != token) return;
            status = UnigramBotSyncActivity.statusText(total == 0 ? stage : stage + ":" + current + "/" + total);
            refresh();
        };
        UnigramBotSync.Callback done = result -> {
            if (disposed || generation != token) { if (result.reviewClosed != null) result.reviewClosed.run(); return; }
            operation = null;
            busy = false;
            status = UnigramBotSyncActivity.statusText(result.message);
            refresh();
            if (result.document != null) {
                try {
                    UnigramSettingsTransferActivity preview = UnigramSettingsTransferActivity.forImport(account, result.document,
                            result.prepareApply, result.applied, result.reviewClosed);
                    dialog.dismiss();
                    if (!parent.presentFragment(preview) && result.reviewClosed != null) result.reviewClosed.run();
                } catch (Exception unavailable) { if (result.reviewClosed != null) result.reviewClosed.run(); }
            }
        };
        switch (action) {
            case SEND: operation = UnigramBotSync.send(account, progress, done); break;
            case RESTORE: operation = UnigramBotSync.receive(account, progress, done); break;
            case DELETE: operation = UnigramBotSync.delete(account, progress, done); break;
            case AUTOMATIC: operation = UnigramBotSync.setEnabled(account, !autoEnabled(), progress, done); break;
        }
        refresh();
    }

    private void runServer(Action action) {
        busy = true;
        final long token = ++generation;
        UnigramServerSync.Callback done = result -> {
            if (disposed || generation != token) return;
            busy = false;
            status = UnigramServerSyncActivity.message(result.message);
            refresh();
            if (result.preview != null) {
                UnigramServerSyncActivity preview = UnigramServerSyncActivity.forPreview(account, result.preview);
                dialog.dismiss();
                parent.presentFragment(preview);
            } else if ("not_connected".equals(result.message)) {
                dialog.dismiss();
                parent.presentFragment(new UnigramServerSyncActivity());
            }
        };
        if (action == Action.DELETE) UnigramServerSync.clearData(account, done);
        else if (action == Action.AUTOMATIC) UnigramServerSync.setEnabled(account, !autoEnabled(), done);
        else UnigramServerSync.synchronize(account, true, action == Action.SEND, done);
        refresh();
    }

    private void confirm(String message, Runnable action) {
        childDialog = new AlertDialog.Builder(parent.getParentActivity(), resources)
                .setTitle(label("Облачные настройки", "Cloud settings")).setMessage(message)
                .setPositiveButton(label("Продолжить", "Continue"), (selected, which) -> { if (!disposed) action.run(); })
                .setNegativeButton(label("Отмена", "Cancel"), null).create();
        childDialog.show();
    }

    private void password(Action next) {
        LinearLayout layout = new LinearLayout(parent.getParentActivity());
        layout.setOrientation(LinearLayout.VERTICAL);
        EditTextBoldCursor input = passwordField(layout, label("Пароль синхронизации", "Sync password"));
        EditTextBoldCursor confirmation = passwordField(layout, label("Повторите пароль", "Confirm password"));
        AlertDialog prompt = new AlertDialog.Builder(parent.getParentActivity(), resources)
                .setTitle(label("Пароль облачной копии", "Cloud copy password"))
                .setMessage(label("Используйте одинаковый отдельный пароль от 8 символов на всех устройствах.",
                        "Use the same separate password of at least 8 characters on all devices."))
                .setView(layout).setPositiveButton(label("Продолжить", "Continue"), null)
                .setNegativeButton(label("Отмена", "Cancel"), null).create();
        childDialog = prompt;
        prompt.setOnDismissListener(dismissed -> { input.setText(""); confirmation.setText(""); });
        prompt.show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            char[] value = new char[input.length()];
            input.getText().getChars(0, value.length, value, 0);
            if (value.length < 8 || value.length > 1024 || !TextUtils.equals(input.getText(), confirmation.getText())) {
                Arrays.fill(value, '\0'); input.setError(label("Пароли должны совпадать, от 8 символов", "Passwords must match and contain at least 8 characters")); return;
            }
            prompt.dismiss();
            busy = true;
            final long token = ++generation;
            operation = UnigramBotSync.configure(account, value, (stage, current, total) -> {
                if (!disposed && generation == token) { status = UnigramBotSyncActivity.statusText(stage); refresh(); }
            }, result -> {
                if (disposed || generation != token) return;
                operation = null; busy = false;
                status = UnigramBotSyncActivity.statusText(result.message); refresh();
                if ("configured".equals(result.message)) prepare(next);
            });
            refresh();
        });
    }

    private EditTextBoldCursor passwordField(LinearLayout layout, String hint) {
        EditTextBoldCursor input = new EditTextBoldCursor(parent.getParentActivity());
        input.setTextSize(16); input.setSingleLine(true); input.setHint(hint);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resources));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        layout.addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 24, 0, 24, 0));
        return input;
    }

    private void dispose() {
        if (disposed) return;
        disposed = true;
        ++generation;
        UnigramBotSync.removeStatusListener(statusListener);
        UnigramServerSync.removeEnabledListener(enabledListener);
        if (childDialog != null) childDialog.dismiss();
        if (operation != null) operation.cancel();
        if (busy && backend == UnigramCloudSyncSettings.Backend.SERVER) UnigramServerSync.policyChanged();
    }
}
