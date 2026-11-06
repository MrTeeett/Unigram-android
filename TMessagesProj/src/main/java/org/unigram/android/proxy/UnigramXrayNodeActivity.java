package org.unigram.android.proxy;

import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import java.util.ArrayList;

/** Native form for one local subscription-node override. */
public final class UnigramXrayNodeActivity extends BaseFragment {
    private final String key;
    private JSONObject outbound;
    private final ArrayList<Row> rows = new ArrayList<>();
    private TextView error;
    private boolean saving, connectOnSave, saved, destroyed;
    private final Runnable progress = this::updated;

    private static final class Row {
        UnigramXrayNodeFields.Field spec;
        LinearLayout wrap;
        EditTextBoldCursor input;
        TextCheckCell check;
        String text() { return check != null ? (check.isChecked() ? "true" : "false") : input.getText().toString(); }
    }

    public UnigramXrayNodeActivity(String key) { this.key = key; }
    private static String label(String ru, String en) { return UnigramXrayUi.label(ru, en); }

    @Override public boolean onFragmentCreate() {
        try { outbound = new JSONObject(UnigramXray.editText(key)).getJSONArray("outbounds").getJSONObject(0); }
        catch (Exception invalid) { return false; }
        return super.onFragmentCreate();
    }

    @Override public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(label("Редактировать прокси", "Edit proxy"));
        actionBar.createMenu().addItemWithWidth(1, R.drawable.ic_ab_done, AndroidUtilities.dp(56))
                .setContentDescription(label("Сохранить", "Save"));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override public void onItemClick(int id) { if (id == -1) finishFragment(); else if (id == 1) save(false); }
        });
        FrameLayout frame = new FrameLayout(context);
        frame.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        ScrollView scroll = new ScrollView(context); scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(context); content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content); frame.addView(scroll, LayoutHelper.createFrame(-1, -1));
        java.util.HashMap<String, String> drafts = new java.util.HashMap<>();
        for (Row row : rows) drafts.put(row.spec.path, row.text());
        rows.clear();
        ArrayList<UnigramXrayNodeFields.Field> fields = UnigramXrayNodeFields.fields(outbound);
        for (String section : new String[]{"main", "account", "transport", "security", "other"}) {
            HeaderCell header = new HeaderCell(context);
            header.setText(section.equals("main") ? label("Основные", "General")
                    : section.equals("account") ? outbound.optString("protocol").toUpperCase(java.util.Locale.ROOT)
                    : section.equals("transport") ? label("Соединение", "Connection")
                    : section.equals("security") ? label("Безопасность", "Security") : label("Дополнительные настройки", "Additional settings"));
            content.addView(header);
            for (UnigramXrayNodeFields.Field spec : fields) {
                if (!spec.section.equals(section)) continue;
                Row row = new Row(); row.spec = spec;
                row.wrap = new LinearLayout(context); row.wrap.setOrientation(LinearLayout.VERTICAL);
                String text = drafts.containsKey(spec.path) ? drafts.get(spec.path) : UnigramXrayNodeFields.text(outbound, spec);
                if (spec.type == UnigramXrayNodeFields.BOOLEAN) {
                    row.check = new TextCheckCell(context);
                    row.check.setTextAndCheck(label(spec.ru, spec.en), text.equals("true"), true);
                    row.check.setOnClickListener(v -> { if (!saving) row.check.setChecked(!row.check.isChecked()); });
                    row.wrap.addView(row.check);
                } else {
                    TextView title = new TextView(context);
                    title.setText(label(spec.ru, spec.en) + (spec.choices == null ? "" : " ▾"));
                    title.setTextSize(14); title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
                    row.wrap.addView(title, LayoutHelper.createLinear(-1, -2, 24, 10, 24, 0));
                    row.input = new EditTextBoldCursor(context);
                    row.input.setSingleLine(true); row.input.setTextSize(16);
                    row.input.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
                    row.input.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText));
                    row.input.setInputType(spec.type == UnigramXrayNodeFields.PORT || spec.type == UnigramXrayNodeFields.NUMBER
                            ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED
                            : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                    row.input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(Math.max(text.length(), spec.path.equals("tag") ? 120 : 8192))});
                    row.input.setHint(label(spec.ru, spec.en)); row.input.setText(text);
                    row.wrap.addView(row.input, LayoutHelper.createLinear(-1, 48, 24, 0, 24, 8));
                    if (spec.choices != null) title.setOnClickListener(v -> {
                        if (saving) return;
                        CharSequence[] choices = new CharSequence[spec.choices.length];
                        for (int i = 0; i < choices.length; i++) choices[i] = spec.choices[i].isEmpty() ? label("По умолчанию", "Default") : spec.choices[i];
                        showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(label(spec.ru, spec.en))
                                .setItems(choices, (d, which) -> row.input.setText(spec.choices[which])).create());
                    });
                    row.input.addTextChangedListener(new android.text.TextWatcher() {
                        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                        public void onTextChanged(CharSequence s, int start, int before, int count) { refreshVisibility(); }
                        public void afterTextChanged(android.text.Editable s) {}
                    });
                }
                rows.add(row); content.addView(row.wrap);
            }
        }
        error = new TextView(context); error.setTextColor(Theme.getColor(Theme.key_text_RedRegular)); error.setTextSize(14);
        content.addView(error, LayoutHelper.createLinear(-1, -2, 24, 8, 24, 8));
        TextSettingsCell connect = new TextSettingsCell(context);
        connect.setText(label("Сохранить и подключить", "Save and connect"), false);
        connect.setOnClickListener(v -> save(true)); content.addView(connect);
        refreshVisibility();
        return fragmentView = frame;
    }

    private String current(String path) { for (Row row : rows) if (row.spec.path.equals(path)) return row.text(); return ""; }
    private boolean visible(UnigramXrayNodeFields.Field field) {
        return (field.network.isEmpty() || field.network.equals(UnigramXrayNodeFields.network(current("streamSettings/network"))))
                && (field.security.isEmpty() || field.security.equals(current("streamSettings/security").trim().toLowerCase(java.util.Locale.ROOT)));
    }
    private void refreshVisibility() { for (Row row : rows) row.wrap.setVisibility(visible(row.spec) ? View.VISIBLE : View.GONE); }

    private void save(boolean connect) {
        if (saving || destroyed) return;
        if (UnigramXray.busy()) { error.setText(label("Дождитесь текущей операции", "Wait for the current operation")); return; }
        try {
            JSONObject edited = new JSONObject(outbound.toString());
            for (Row row : rows) {
                if (!visible(row.spec)) continue;
                String text = row.text();
                boolean valid = !row.spec.required || !text.trim().isEmpty();
                if (row.spec.type == UnigramXrayNodeFields.PORT || row.spec.type == UnigramXrayNodeFields.NUMBER) {
                    try {
                        int number = text.isEmpty() && !row.spec.required ? 0 : Integer.parseInt(text);
                        if (row.spec.type == UnigramXrayNodeFields.PORT) valid &= number >= 1 && number <= 65535;
                    } catch (NumberFormatException invalid) { valid = false; }
                }
                if (!valid) { row.input.setError(label("Проверьте значение", "Check this value")); row.input.requestFocus(); return; }
                UnigramXrayNodeFields.apply(edited, row.spec, text);
            }
            connectOnSave = connect;
            UnigramXray.edit(key, new JSONObject().put("outbounds", new JSONArray().put(edited)).toString());
            saving = UnigramXray.busy();
            if (!saving) error.setText(UnigramXrayUi.statusText(UnigramXray.status()));
        } catch (Exception invalid) { error.setText(label("Не удалось подготовить конфигурацию", "Could not prepare the configuration")); }
    }

    private void updated() {
        if (destroyed) return;
        if (saving && !UnigramXray.busy()) {
            saving = false;
            saved = UnigramXray.status().equals("edited");
            if (!saved && error != null) error.setText(UnigramXrayUi.statusText(UnigramXray.status()));
        }
        if (!saved || isPaused() || org.telegram.messenger.ApplicationLoader.mainInterfacePaused) return;
        saved = false;
        if (connectOnSave && !UnigramXray.editText(key).isEmpty()
                && !(UnigramXray.selected().equals(key) && (UnigramXray.active() || UnigramXray.status().equals("starting")))) {
            UnigramXray.select(key);
            if (UnigramXray.selected().equals(key) && !UnigramXray.active() && !UnigramXray.status().equals("starting")) UnigramXray.setEnabled(true);
        }
        finishFragment();
    }
    @Override public void onResume() { super.onResume(); UnigramXray.addListener(progress); updated(); }
    @Override public void onPause() { super.onPause(); }
    @Override public void onFragmentDestroy() {
        destroyed = true; UnigramXray.removeListener(progress);
        if (saving) UnigramXray.cancelUpdate();
        for (Row row : rows) if (row.input != null) row.input.setText("");
        rows.clear(); outbound = null; super.onFragmentDestroy();
    }
}
