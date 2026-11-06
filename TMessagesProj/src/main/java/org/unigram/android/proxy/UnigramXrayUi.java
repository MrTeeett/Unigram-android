package org.unigram.android.proxy;

import android.text.InputFilter;
import android.text.InputType;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.json.JSONObject;
import org.unigram.android.settings.UnigramGeneralSettings;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import java.util.ArrayList;

/** Xray actions shared by Telegram's proxy list and subscription settings. */
public final class UnigramXrayUi {
    private UnigramXrayUi() {}

    public static final class Node {
        public final String key, name;
        public final boolean edited;
        Node(String key, String name, boolean edited) {
            this.key = key; this.name = name; this.edited = edited;
        }
    }

    public static ArrayList<Node> nodes() {
        ArrayList<Node> result = new ArrayList<>();
        JSONArray sources = UnigramXray.sources();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.optJSONObject(i);
            if (source == null) continue;
            JSONArray nodes = source.optJSONArray("nodes");
            if (nodes == null) continue;
            for (int j = 0; j < nodes.length(); j++) {
                JSONObject node = nodes.optJSONObject(j);
                if (node != null) result.add(new Node(source.optString("id") + ":" + node.optString("id"),
                        node.optString("name"), node.optBoolean("edited")));
            }
        }
        return result;
    }

    public static void select(Node node) {
        if (node.key.equals(UnigramXray.selected()) && (UnigramXray.active() || "starting".equals(UnigramXray.status()))) return;
        boolean running = UnigramXray.enabled() || UnigramXray.active();
        UnigramXray.select(node.key);
        if (!running && UnigramXray.selected().equals(node.key)) UnigramXray.setEnabled(true);
    }

    public static void addProxy(BaseFragment fragment) {
        fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity())
                .setTitle(label("Добавить прокси", "Add proxy"))
                .setItems(new CharSequence[]{"SOCKS5 / MTProto", label("Xray / подписка", "Xray / subscription"), label("Добавить по QR-коду", "Add from QR code")},
                        (dialog, which) -> {
                            if (which == 0) fragment.presentFragment(new org.telegram.ui.ProxySettingsActivity());
                            else if (which == 1) input(fragment, 0, null);
                            else fragment.presentFragment(new UnigramXrayActivity(true));
                        }).create());
    }

    public static String label(String ru, String en) { return UnigramGeneralSettings.russian() ? ru : en; }
    public static String statusText(String value) {
        switch (value) {
            case "on": return label("Xray включён", "Xray is on");
            case "auto_on": return label("Xray включён автоматически", "Xray started automatically");
            case "starting": return label("Запуск Xray…", "Starting Xray…");
            case "start_failed": return label("Не удалось запустить Xray. Проверьте узел и повторите включение.", "Xray could not start. Check the node and try enabling it again.");
            case "updating": return label("Загрузка и проверка узлов…", "Downloading and validating nodes…");
            case "updated": return label("Узлы обновлены", "Nodes updated");
            case "update_failed": return label("Не удалось обновить подписку. Прежние узлы сохранены. Проверьте ссылку и соединение.", "Subscription update failed. Previous nodes were kept. Check the URL and connection.");
            case "no_nodes": return label("Добавьте подписку и выберите узел", "Add a subscription and select a node");
            case "invalid_url": return label("Нужна HTTPS-ссылка без логина, пароля и фрагмента", "Use an HTTPS URL without user credentials or a fragment");
            case "storage_failed": return label("Не удалось сохранить настройки Xray", "Could not save Xray settings");
            case "edited": return label("Локальные настройки узла сохранены", "Local node settings saved");
            case "edit_failed": return label("Нужен один корректный узел в JSON outbounds", "Enter one valid node in JSON outbounds");
            case "checking": return label("Проверка HTTPS через узлы…", "Testing HTTPS through nodes…");
            case "checked": return label("Проверка узлов завершена", "Node checks completed");
            case "check_partial": return label("Проверена часть узлов; достигнут лимит времени", "Some nodes checked; time limit reached");
            case "check_failed": return label("Не удалось завершить проверку узлов", "Could not complete node checks");
            case "webview_unsupported": return label("Установленный Android WebView не поддерживает эту настройку", "The installed Android WebView does not support this setting");
            case "busy": return label("Дождитесь операции; можно сохранить до 8 источников", "Wait for the operation; up to 8 sources can be saved");
            case "cancelled": return label("Обновление отменено", "Update cancelled");
            default: return UnigramXray.active() ? label("Xray включён", "Xray is on") : label("Xray выключен", "Xray is off");
        }
    }

    public static void input(BaseFragment fragment, int mode, String key) {
        input(fragment, mode, key, "");
    }

    public static boolean input(BaseFragment fragment, int mode, String key, String initialText) {
        boolean interval = mode == 1, delay = mode == 2, edit = mode == 3, sourceUrl = mode == 4, numeric = interval || delay;
        LinearLayout layout = new LinearLayout(fragment.getParentActivity()); layout.setOrientation(LinearLayout.VERTICAL);
        EditTextBoldCursor field = new EditTextBoldCursor(fragment.getParentActivity());
        field.setTextSize(16); field.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        field.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint));
        field.setHint(interval ? label("Часы: 1–168", "Hours: 1–168") : delay ? label("Секунды: 1–300", "Seconds: 1–300")
                : edit ? "JSON outbounds" : label("HTTPS-подписка или ссылки на узлы", "HTTPS subscription or node links"));
        field.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(numeric ? 3 : UnigramXrayConfig.MAX_BYTES)});
        if (interval) field.setText(Integer.toString(UnigramXray.intervalHours()));
        else if (delay) field.setText(Integer.toString(UnigramXray.autoDelaySeconds()));
        else if (edit) field.setText(UnigramXray.editText(key));
        else if (sourceUrl) field.setText(UnigramXray.sourceUrl(key));
        else if (mode == 0) field.setText(initialText);
        layout.addView(field, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, numeric ? 48 : 200, 24, 0, 24, 0));
        AlertDialog dialog = new AlertDialog.Builder(fragment.getParentActivity()).setTitle(interval ? label("Интервал обновления", "Update interval")
                : delay ? label("Задержка автовключения", "Auto-start delay") : edit ? label("Локальные настройки узла", "Local node settings")
                : sourceUrl ? label("Изменить ссылку подписки", "Change subscription URL") : label("Добавить источник", "Add source"))
                .setView(layout).setPositiveButton(label("Сохранить", "Save"), null).setNegativeButton(label("Отмена", "Cancel"), null).create();
        boolean[] saving = {false};
        Runnable progress = () -> {
            if (!saving[0] || UnigramXray.busy()) return;
            saving[0] = false;
            if (UnigramXray.status().equals(edit ? "edited" : "updated")) dialog.dismiss();
            else field.setError(statusText(UnigramXray.status()));
        };
        if (fragment.showDialog(dialog, ignored -> {
            UnigramXray.removeListener(progress);
            if (saving[0]) UnigramXray.cancelUpdate();
            field.setText("");
        }) == null) { field.setText(""); return false; }
        if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) == null) { dialog.dismiss(); return false; }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            if (saving[0]) return;
            String text = field.getText().toString();
            if (numeric) {
                try {
                    int value = Integer.parseInt(text);
                    if (value < 1 || value > (delay ? 300 : 168)) throw new NumberFormatException();
                    if (delay) UnigramXray.setAutoDelaySeconds(value); else UnigramXray.setIntervalHours(value);
                }
                catch (NumberFormatException invalid) { AndroidUtilities.shakeView(field); return; }
            } else {
                if (text.trim().isEmpty()) { AndroidUtilities.shakeView(field); return; }
                if (UnigramXray.busy()) { field.setError(label("Дождитесь завершения текущей операции", "Wait for the current operation")); return; }
                if (edit) UnigramXray.edit(key, text); else if (sourceUrl) UnigramXray.updateSourceUrl(key, text); else UnigramXray.add(text);
                if (UnigramXray.busy()) saving[0] = true; else field.setError(statusText(UnigramXray.status()));
                return;
            }
            field.setText(""); dialog.dismiss();
        });
        if (!numeric) UnigramXray.addListener(progress);
        return true;
    }

    public static String nodeLabel(String key, boolean edited) {
        Integer delay = UnigramXray.delay(key);
        return (edited ? label("Изменён · ", "Edited · ") : "")
                + (delay == null ? label("Не проверен", "Not tested") : delay >= 0 ? delay + label(" мс", " ms")
                : delay == -3 ? label("Проверка…", "Testing…") : delay == -2 ? label("Таймаут", "Timed out") : label("Недоступен", "Unavailable"));
    }

    public static void checkNodes(BaseFragment fragment, String key) {
        if (!UnigramXray.active()) { UnigramXray.checkNodes(key); return; }
        fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity()).setTitle(label("Проверка прокси", "Test proxies"))
                .setMessage(label("На время проверки соединение через Xray приостановится, затем возобновится. Проверить узлы?",
                        "The Xray connection will pause during the check, then resume. Test nodes?"))
                .setPositiveButton(label("Проверить", "Test"), (dialog, which) -> UnigramXray.checkNodes(key))
                .setNegativeButton(label("Отмена", "Cancel"), null).create());
    }

    public static void nodeActions(BaseFragment fragment, String key) {
        fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity()).setTitle(label("Настройки узла", "Node settings"))
                .setItems(new CharSequence[]{label("Редактировать", "Edit"), label("Проверить", "Test"), label("Дополнительно: JSON", "Advanced: JSON"), label("Сбросить локальные правки", "Reset local edits")},
                        (dialog, which) -> {
                            if (which == 0) fragment.presentFragment(new UnigramXrayNodeActivity(key));
                            else if (which == 1) checkNodes(fragment, key);
                            else if (which == 2) input(fragment, 3, key);
                            else UnigramXray.resetEdit(key);
                        }).create());
    }

}
