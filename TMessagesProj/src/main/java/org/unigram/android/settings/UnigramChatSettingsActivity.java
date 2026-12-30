package org.unigram.android.settings;

import org.unigram.android.transcription.UnigramLocalTranscription;

import android.text.InputFilter;
import android.text.InputType;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.SlideIntChooseView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.HashMap;

public class UnigramChatSettingsActivity extends UnigramSettingsFragment {
    private final HashMap<Integer, JSONObject> rows = new HashMap<>();

    protected boolean includesGroup(String id) {
        return !"premium".equals(id) && !"transcribe".equals(id);
    }

    protected int firstRowId() { return 1; }

    @Override
    public void onResume() {
        super.onResume();
        if (listView != null && listView.adapter != null) listView.adapter.update(false);
    }

    @Override
    protected CharSequence getTitle() {
        return UnigramChatSettings.title();
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        rows.clear();
        JSONArray groups = UnigramChatSettings.groups();
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group == null || !includesGroup(group.optString("id"))) continue;
            items.add(UItem.asHeader(UnigramChatSettings.localized(group.optJSONObject("title"))));
            JSONArray settings = group.optJSONArray("settings");
            for (int j = 0; j < settings.length(); j++) {
                JSONObject row = settings.optJSONObject(j);
                String key = row.optString("key");
                if (key.equals("LocalTranscriptionDevice")) continue;
                String parent = row.optString("parent");
                boolean tinyAsrModel = key.equals("LocalTranscriptionModel") && UnigramLocalTranscription.tinyAsrSelected();
                if (!isSearchIndexing() && !parent.isEmpty() && !tinyAsrModel) {
                    Object expected = row.opt("visibleWhen");
                    if (expected instanceof Boolean ? UnigramChatSettings.bool(parent) != (Boolean) expected
                            : UnigramChatSettings.integer(parent) != row.optInt("visibleWhen")) continue;
                }
                int id = rows.size() + firstRowId();
                String title = UnigramChatSettings.localized(row.optJSONObject("title"));
                JSONObject descriptionLabels = row.optJSONObject("description");
                String description = descriptionLabels == null ? null : UnigramChatSettings.localized(descriptionLabels);
                if (isSearchIndexing()) {
                    UItem item = UnigramGeneralSettingsCell.Factory.of(id, title, description, null, false, false, true);
                    item.object2 = row;
                    items.add(item);
                } else if (!UnigramChatSettings.available(key)) {
                    items.add(UnigramGeneralSettingsCell.Factory.of(id, title, description,
                            row.has("deferredTask") ? (UnigramChatSettings.russian() ? "Запланировано" : "Planned")
                                    : (UnigramChatSettings.russian() ? "Пока не перенесено" : "Not ported yet"),
                            false, false, false));
                } else if (key.equals("SyncDeletedMessages")) {
                    boolean server = UnigramServerSync.historyAvailable(currentAccount);
                    boolean enabled = server && UnigramChatSettings.bool("EnableSaveDeletedMessages");
                    String detail = !server ? (UnigramChatSettings.russian() ? "Доступно только через сервер" : "Available with server sync only")
                            : !enabled ? (UnigramChatSettings.russian() ? "Включите сохранение удалённых сообщений" : "Enable saving deleted messages") : description;
                    items.add(UnigramGeneralSettingsCell.Factory.of(id, title, detail, null,
                            UnigramServerSync.historyEnabled(currentAccount), true, enabled));
                } else if (row.optString("type").equals("boolean")) {
                    items.add(UnigramGeneralSettingsCell.Factory.of(id, title, description, null,
                            UnigramChatSettings.bool(key), true, true));
                } else {
                    String value = row.optString("type").equals("choice")
                            ? choiceLabel(row) : tinyAsrModel ? "Telegram TinyASR" : key.equals("LocalTranscriptionModel")
                            ? org.unigram.android.transcription.WhisperModelManager.getInstance().getModelName(
                                    org.unigram.android.transcription.WhisperModelManager.getInstance().getSelectedModel())
                            : key.equals("TextStyleOrder")
                            ? (UnigramChatSettings.russian() ? "Изменить порядок" : "Reorder") : UnigramChatSettings.text(key);
                    if (key.equals("MessageHistoryLimitMB")) value += UnigramChatSettings.russian() ? " МБ" : " MB";
                    items.add(UnigramGeneralSettingsCell.Factory.of(id, title, description, value,
                            false, false, true));
                }
                rows.put(id, row);
            }
            items.add(UItem.asShadow(null));
        }
        items.add(UItem.asShadow(UnigramChatSettings.russian()
                ? "Для полного применения изменений перезапустите приложение."
                : "Restart the app to apply all changes."));
    }

    private static String[] choices(JSONObject row) {
        JSONArray values = row.optJSONObject("choices").optJSONArray(UnigramChatSettings.russian() ? "ru" : "en");
        String[] result = new String[values.length()];
        for (int i = 0; i < result.length; i++) result[i] = values.optString(i);
        return result;
    }

    private static String choiceLabel(JSONObject row) {
        JSONArray values = row.optJSONArray("values");
        int selected = UnigramChatSettings.integer(row.optString("key"));
        for (int i = 0; i < values.length(); i++) {
            if (values.optInt(i) == selected) return choices(row)[i];
        }
        return "";
    }

    private void save(String key, Object value) {
        try {
            UnigramChatSettings.set(key, value);
        } catch (IllegalArgumentException e) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error,
                    UnigramChatSettings.russian() ? "Недопустимое значение" : "Invalid value").show();
            return;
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
        if (!UnigramChatSettings.available(key)) return;
        String title = UnigramChatSettings.localized(row.optJSONObject("title"));
        if (key.equals("ResetMessageHistory")) {
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(title)
                    .setMessage(org.unigram.android.history.UnigramHistoryActivity.label(
                            "Удалить всю локальную историю и закладки текущего аккаунта?", "Delete all local history and bookmarks for this account?"))
                    .setPositiveButton(LocaleController.getString(R.string.Clear), (dialog, which) ->
                            org.unigram.android.history.UnigramMessageHistory.reset(currentAccount, success -> {
                                if (getParentActivity() != null) BulletinFactory.of(this).createSimpleBulletin(
                                        success ? R.raw.contact_check : R.raw.error,
                                        org.unigram.android.history.UnigramHistoryActivity.label(success ? "Хранилище очищено" : "Не удалось очистить хранилище",
                                                success ? "Storage cleared" : "Storage could not be cleared")).show();
                            }))
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
        } else if (key.equals("SyncDeletedMessages")) {
            if (!UnigramServerSync.historyAvailable(currentAccount)
                    || !UnigramChatSettings.bool("EnableSaveDeletedMessages")) return;
            UnigramServerSync.setHistoryEnabled(currentAccount, !UnigramServerSync.historyEnabled(currentAccount), result -> {
                if (isFinished) return;
                if ("not_connected".equals(result.message)) presentFragment(new UnigramServerSyncActivity());
                else if (!"history_enabled".equals(result.message) && !"history_paused".equals(result.message)) {
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.error, UnigramServerSyncActivity.message(result.message)).show();
                }
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
            });
        } else if (key.equals("LocalTranscriptionModel")) {
            presentFragment(UnigramLocalTranscription.tinyAsrSelected()
                    ? new org.telegram.ui.Dictation.SpeechSettingsActivity()
                    : new org.unigram.android.transcription.LocalTranscriptionModelsActivity());
        } else if (key.equals("LocalTranscriptionThreads")) {
            int maximum = Math.max(1, Math.min(16, Runtime.getRuntime().availableProcessors()));
            int[] selected = {Math.max(0, Math.min(maximum, UnigramChatSettings.integer(key)))};
            SlideIntChooseView slider = new SlideIntChooseView(getParentActivity(), getResourceProvider());
            slider.setContentDescription(title);
            slider.set(selected[0], SlideIntChooseView.Options.make(0, 0, maximum,
                    value -> value == 0 ? (UnigramChatSettings.russian() ? "Авто" : "Auto")
                            : Integer.toString(value)), value -> selected[0] = value);
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(title).setView(slider)
                    .setPositiveButton(LocaleController.getString(R.string.Save), (dialog, which) -> save(key, selected[0]))
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
        } else if (key.equals("TextStyleOrder")) {
            editFormattingOrder();
        } else if (row.optString("type").equals("boolean")) {
            boolean checked = !UnigramChatSettings.bool(key);
            if (view instanceof UnigramGeneralSettingsCell) {
                ((UnigramGeneralSettingsCell) view).setChecked(checked);
            }
            save(key, checked);
        } else if (row.optString("type").equals("choice")) {
            String[] labels = choices(row);
            showDialog(new UnigramSettingsChoiceDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(title)
                    .setItems(labels, (dialog, which) -> save(key, row.optJSONArray("values").optInt(which)))
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
        } else {
            EditTextBoldCursor input = new EditTextBoldCursor(getParentActivity());
            input.setSingleLine(true);
            input.setTextSize(18);
            input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
            input.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1024)});
            if (key.equals("MessageHistoryLimitMB")) {
                input.setInputType(InputType.TYPE_CLASS_NUMBER);
                input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
            }
            input.setText(UnigramChatSettings.text(key));
            input.setSelection(input.length());
            input.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), AndroidUtilities.dp(8));
            AlertDialog editor = new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(title).setView(input)
                    .setPositiveButton(LocaleController.getString(R.string.Save), null)
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null).create();
            showDialog(editor);
            editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                if (key.equals("MessageHistoryLimitMB")) {
                    button.setEnabled(false);
                    org.unigram.android.history.UnigramMessageHistory.changeLimit(input.getText().toString(), success -> {
                        if (isFinished) return;
                        button.setEnabled(true);
                        if (!success) {
                            input.setError(UnigramChatSettings.russian()
                                    ? "Введите 1–256 МБ; лимит должен вмещать закладки всех аккаунтов"
                                    : "Enter 1–256 MB; the limit must fit bookmarks in every account");
                            return;
                        }
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                        editor.dismiss();
                    });
                    return;
                }
                try {
                    UnigramChatSettings.set(key, input.getText().toString());
                } catch (IllegalArgumentException invalid) {
                    input.setError(key.equals("MessageHistoryLimitMB")
                            ? (UnigramChatSettings.russian() ? "Введите число от 1 до 256" : "Enter a number from 1 to 256")
                            : (UnigramChatSettings.russian() ? "Недопустимое значение" : "Invalid value"));
                    return;
                }
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.reloadInterface);
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
                editor.dismiss();
            });
            input.requestFocus();
            AndroidUtilities.showKeyboard(input);
        }
    }

    private void editFormattingOrder() {
        ArrayList<String> order = UnigramChatMenu.formattingOrder();
        String[] titles = new String[order.size()];
        for (int i = 0; i < titles.length; i++) titles[i] = (i + 1) + ". " + UnigramChatMenu.formattingTitle(order.get(i));
        showDialog(new UnigramSettingsChoiceDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(UnigramChatSettings.russian() ? "Выберите пункт для перемещения" : "Choose an item to move")
                .setItems(titles, (dialog, from) -> {
                    showDialog(new UnigramSettingsChoiceDialog.Builder(getParentActivity(), getResourceProvider())
                            .setTitle(UnigramChatSettings.russian() ? "Новое место в меню" : "New position in menu")
                            .setItems(titles, (targetDialog, to) -> {
                                String name = order.remove(from);
                                order.add(to, name);
                                save("TextStyleOrder", android.text.TextUtils.join(",", order));
                                editFormattingOrder();
                            }).setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
                })
                .setNeutralButton(UnigramChatSettings.russian() ? "Сбросить" : "Reset", (dialog, which) -> {
                    save("TextStyleOrder", android.text.TextUtils.join(",", UnigramChatMenu.FORMAT_NAMES));
                })
                .setNegativeButton(LocaleController.getString(R.string.Done), null).create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
