package org.unigram.android.settings;

import android.text.InputFilter;
import android.view.View;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ContactsController;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.io.File;
import java.util.HashMap;

public final class UnigramGeneralSettingsActivity extends UnigramSettingsFragment {
    private final HashMap<Integer, JSONObject> rows = new HashMap<>();

    @Override
    protected CharSequence getTitle() {
        return UnigramGeneralSettings.title();
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        rows.clear();
        JSONArray groups = UnigramGeneralSettings.groups();
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            items.add(UItem.asHeader(UnigramGeneralSettings.localized(group.optJSONObject("title"))));
            JSONArray settings = group.optJSONArray("settings");
            for (int j = 0; j < settings.length(); j++) {
                JSONObject row = settings.optJSONObject(j);
                String key = row.optString("key");
                String parent = row.optString("parent");
                if (!isSearchIndexing() && !parent.isEmpty()) {
                    Object expected = row.opt("visibleWhen");
                    if (expected instanceof Boolean ? UnigramGeneralSettings.bool(parent) != (Boolean) expected
                            : UnigramGeneralSettings.integer(parent) != row.optInt("visibleWhen")) continue;
                }
                int id = rows.size() + 1;
                String title = UnigramGeneralSettings.localized(row.optJSONObject("title"));
                JSONObject descriptionLabels = row.optJSONObject("description");
                String description = descriptionLabels == null ? null : UnigramGeneralSettings.localized(descriptionLabels);
                if (isSearchIndexing()) {
                    UItem item = UnigramGeneralSettingsCell.Factory.of(id, title, description, null, false, false, true);
                    item.object2 = row;
                    items.add(item);
                } else if (!UnigramGeneralSettings.available(key)) {
                    items.add(UnigramGeneralSettingsCell.Factory.of(id, title, description,
                            UnigramGeneralSettings.russian() ? "Пока не перенесено" : "Not ported yet",
                            false, false, false));
                } else if (row.optString("type").equals("boolean")) {
                    items.add(UnigramGeneralSettingsCell.Factory.of(id, title, description, null,
                            UnigramGeneralSettings.bool(key), true, true));
                } else {
                    String value = row.optString("type").equals("choice")
                            ? choices(row)[UnigramGeneralSettings.integer(key)] : UnigramGeneralSettings.text(key);
                    if (key.equals("customSavePath")) {
                        description = downloadPath();
                        value = null;
                    }
                    items.add(UnigramGeneralSettingsCell.Factory.of(id, title, description, value,
                            false, false, true));
                }
                rows.put(id, row);
            }
            items.add(UItem.asShadow(null));
        }
        items.add(UItem.asShadow(UnigramGeneralSettings.russian()
                ? "Для полного применения изменений перезапустите приложение. Настройка ID / DC показывает DC фотографии профиля, а не домашний DC аккаунта."
                : "Restart the app to apply all changes. ID / DC shows the profile photo DC, not the account's home DC."));
    }

    private static String[] choices(JSONObject row) {
        JSONArray values = row.optJSONObject("choices").optJSONArray(UnigramGeneralSettings.russian() ? "ru" : "en");
        String[] result = new String[values.length()];
        for (int i = 0; i < result.length; i++) result[i] = values.optString(i);
        return result;
    }

    private static String downloadPath() {
        File result = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        String configured = UnigramGeneralSettings.text("customSavePath");
        if (!configured.isEmpty()) result = new File(result, configured);
        if (UnigramGeneralSettings.bool("SaveToChatSubfolder")) result = new File(result, "<chat_name>");
        return result.getAbsolutePath();
    }

    private void save(String key, Object value) {
        try {
            UnigramGeneralSettings.set(key, value);
        } catch (IllegalArgumentException e) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error,
                    UnigramGeneralSettings.russian() ? "Недопустимое значение" : "Invalid value").show();
            return;
        }
        if (key.equals("PushServiceType")) {
            boolean inApp = (Integer) value == 0;
            UnigramGeneralSettings.set("PushServiceTypeInAppDialog", inApp);
            if (inApp) {
                org.telegram.messenger.MessagesController.getGlobalNotificationsSettings().edit()
                        .putBoolean("pushService", true).putBoolean("pushConnection", true).apply();
                for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) {
                    if (UserConfig.getInstance(i).isClientActivated()) {
                        org.telegram.tgnet.ConnectionsManager.getInstance(i).setPushConnectionEnabled(true);
                    }
                }
            }
            org.telegram.messenger.PushListenerController.reconcilePushRegistration();
            org.telegram.messenger.ApplicationLoader.startPushService();
            org.telegram.messenger.PushListenerController.getProvider().onRequestPushToken();
        } else if (key.equals("PushServiceTypeUnifiedGateway")) {
            org.telegram.messenger.PushListenerController.getProvider().onRequestPushToken();
        } else if (key.equals("PushServiceTypeInAppDialog")) {
            org.telegram.messenger.ApplicationLoader.applicationContext.stopService(
                    new android.content.Intent(org.telegram.messenger.ApplicationLoader.applicationContext,
                            org.telegram.messenger.NotificationsService.class));
            org.telegram.messenger.ApplicationLoader.startPushService();
        }
        if (key.equals("DisableSystemAccount")) {
            if ((Boolean) value) getContactsController().deleteUnknownAppAccounts();
            for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) {
                ContactsController.getInstance(i).checkAppAccount();
            }
        }
        if (key.equals("SortByUnread")) {
            for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) {
                if (UserConfig.getInstance(i).isClientActivated()) {
                    org.telegram.messenger.MessagesController.getInstance(i).sortDialogs(null);
                }
            }
        }
        if (key.equals("NameOrder")) {
            LocaleController.nameDisplayOrder = (Integer) value == 0 ? 2 : 1;
        }
        if (key.equals("IgnoreUnreadCount")) {
            for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) {
                if (UserConfig.getInstance(i).isClientActivated()) {
                    MessagesStorage.getInstance(i).updateMutedDialogsFiltersCounters();
                }
            }
        }
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.reloadInterface);
        getNotificationCenter().postNotificationName(NotificationCenter.dialogsNeedReload);
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        JSONObject row = rows.get(item.id);
        if (row == null || getParentActivity() == null) return;
        String key = row.optString("key");
        if (!UnigramGeneralSettings.available(key)) return;
        String title = UnigramGeneralSettings.localized(row.optJSONObject("title"));
        if (row.optString("type").equals("boolean")) {
            boolean checked = !UnigramGeneralSettings.bool(key);
            if (view instanceof UnigramGeneralSettingsCell) {
                ((UnigramGeneralSettingsCell) view).setChecked(checked);
            }
            save(key, checked);
        } else if (row.optString("type").equals("choice")) {
            showDialog(new UnigramSettingsChoiceDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(title)
                    .setItems(choices(row), (dialog, which) -> save(key, which))
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
        } else {
            EditTextBoldCursor input = new EditTextBoldCursor(getParentActivity());
            input.setSingleLine(true);
            input.setTextSize(18);
            input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
            input.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1024)});
            if (key.equals("customSavePath")) {
                input.setHint(UnigramGeneralSettings.russian()
                        ? "Оставьте пустым, чтобы сохранять напрямую в «Загрузки»"
                        : "Leave blank to save directly");
            }
            input.setText(UnigramGeneralSettings.text(key));
            input.setSelection(input.length());
            input.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), AndroidUtilities.dp(8));
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(title).setView(input)
                    .setPositiveButton(LocaleController.getString(R.string.Save), (dialog, which) -> save(key, input.getText().toString()))
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
            input.requestFocus();
            AndroidUtilities.showKeyboard(input);
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        JSONObject row = rows.get(item.id);
        if (row == null || getParentActivity() == null || !row.optString("key").equals("PushServiceTypeUnifiedGateway")) return false;
        long count = org.telegram.messenger.UnifiedPushService.getNumOfReceivedNotifications();
        long elapsed = (android.os.SystemClock.elapsedRealtime()
                - org.telegram.messenger.UnifiedPushService.getLastReceivedNotification()) / 1000;
        String message = count == 0
                ? (UnigramGeneralSettings.russian() ? "Уведомления ещё не получены" : "No notifications received yet")
                : (UnigramGeneralSettings.russian() ? "Получено: " : "Received: ") + count + "\n"
                    + (UnigramGeneralSettings.russian() ? "С последнего: " : "Since last: ") + elapsed + " s";
        message += "\n\nEndpoint: " + org.telegram.messenger.SharedConfig.pushString;
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle("UnifiedPush").setMessage(message)
                .setPositiveButton(LocaleController.getString(R.string.OK), null).create());
        return true;
    }
}
