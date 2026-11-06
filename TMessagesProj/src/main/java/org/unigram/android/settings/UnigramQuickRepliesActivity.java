package org.unigram.android.settings;

import android.content.SharedPreferences;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import org.unigram.shared.contracts.UnigramQuickReply;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import java.io.IOException;
import java.util.ArrayList;

public final class UnigramQuickRepliesActivity extends UniversalFragment {
    private SharedPreferences.OnSharedPreferenceChangeListener listener;
    public UnigramQuickRepliesActivity(int account) { currentAccount = account; }
    private static String label(String ru, String en) { return UnigramGhostSettings.label(ru, en); }
    public static String title() { return label("Локальные быстрые ответы", "Local quick replies"); }
    @Override protected CharSequence getTitle() { return title(); }
    @Override public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        listener = (preferences, key) -> AndroidUtilities.runOnUIThread(this::refresh);
        UnigramPremiumSettings.preferences().registerOnSharedPreferenceChangeListener(listener);
        return true;
    }
    @Override public void onFragmentDestroy() {
        if (listener != null) UnigramPremiumSettings.preferences().unregisterOnSharedPreferenceChangeListener(listener);
        listener = null;
        super.onFragmentDestroy();
    }
    private void refresh() { if (listener != null && listView != null) listView.adapter.update(true); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asShadow(label(
                "32 шаблона. Удерживайте скрепку в чате, чтобы вставить ответ в поле набора. Отправка выполняется обычной кнопкой. Синхронизация шаблонов выбирается в настройках переноса.",
                "32 templates. Hold the attachment button in a chat to insert a reply into the composer. Send it with the normal Send button. Select template sync in settings transfer.")));
        for (int slot = 1; slot <= UnigramQuickReply.SLOTS; slot++) {
            UnigramQuickReply.Reply reply = UnigramQuickReplies.get(currentAccount, slot);
            items.add(UnigramGeneralSettingsCell.Factory.button(slot, label("Шаблон ", "Template ") + slot,
                    reply.empty() ? label("Добавить", "Add") : reply.title));
        }
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id < 1 || item.id > UnigramQuickReply.SLOTS || getParentActivity() == null) return;
        final UnigramSettingsFile.Account account;
        try { account = UnigramSettingsTransfer.account(currentAccount); }
        catch (IOException unavailable) { return; }
        int slot = item.id;
        UnigramQuickReply.Reply reply = UnigramQuickReplies.get(currentAccount, slot);
        LinearLayout fields = new LinearLayout(getParentActivity());
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), AndroidUtilities.dp(8));
        EditTextBoldCursor name = input(true), text = input(false);
        name.setHint(label("Название", "Title"));
        name.setText(reply.title);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        text.setHint(label("Текст ответа", "Reply text"));
        text.setText(reply.text);
        text.setMinLines(5);
        text.setMaxLines(10);
        text.setGravity(Gravity.TOP);
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(UnigramQuickReply.MAX_BYTES)});
        fields.addView(name, new LinearLayout.LayoutParams(-1, -2));
        fields.addView(text, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(label("Шаблон ", "Template ") + slot).setView(fields)
                .setPositiveButton(LocaleController.getString(R.string.Save), null)
                .setNeutralButton(LocaleController.getString(R.string.Clear), (d, which) -> {
                    if (matches(currentAccount, account) && UnigramQuickReplies.set(currentAccount, slot, UnigramQuickReply.parse(""))) refresh();
                    else error();
                }).setNegativeButton(LocaleController.getString(R.string.Cancel), null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                UnigramQuickReply.Reply changed = UnigramQuickReply.of(name.getText().toString().trim(), text.getText().toString());
                if (!matches(currentAccount, account) || !UnigramQuickReplies.set(currentAccount, slot, changed)) { error(); return; }
                dialog.dismiss();
                refresh();
            } catch (IllegalArgumentException invalid) {
                text.setError(label("Заполните название и текст. Шаблон должен помещаться в 4 КБ; название — в 128 байт.",
                        "Enter a title and text. The template must fit in 4 KB; the title in 128 bytes."));
            }
        });
        name.requestFocus();
        AndroidUtilities.showKeyboard(name);
    }
    private EditTextBoldCursor input(boolean singleLine) {
        EditTextBoldCursor result = new EditTextBoldCursor(getParentActivity());
        result.setSingleLine(singleLine);
        result.setTextSize(16);
        result.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        result.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, getResourceProvider()));
        result.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        return result;
    }
    private void error() { if (getParentActivity() != null) BulletinFactory.of(this).createSimpleBulletin(R.raw.error, label("Не удалось сохранить шаблон", "Could not save the template")).show(); }
    private static boolean matches(int slot, UnigramSettingsFile.Account account) {
        try { return account.matches(UnigramSettingsTransfer.account(slot)); }
        catch (IOException unavailable) { return false; }
    }
    public static void showPicker(BaseFragment fragment, int slot, Utilities.Callback<String> insert) {
        if (fragment == null || fragment.getParentActivity() == null || !UnigramPremiumSettings.get(slot).enabled) return;
        final UnigramSettingsFile.Account account;
        try { account = UnigramSettingsTransfer.account(slot); }
        catch (IOException unavailable) { return; }
        ArrayList<String> labels = new ArrayList<>(), texts = new ArrayList<>();
        for (int i = 1; i <= UnigramQuickReply.SLOTS; i++) {
            UnigramQuickReply.Reply reply = UnigramQuickReplies.get(slot, i);
            if (reply.empty()) continue;
            labels.add(i + ". " + reply.title);
            texts.add(reply.text);
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity(), fragment.getResourceProvider())
                .setTitle(title())
                .setNeutralButton(label("Изменить шаблоны", "Edit templates"), (d, which) -> {
                    if (matches(slot, account)) fragment.presentFragment(new UnigramQuickRepliesActivity(slot));
                }).setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        if (labels.isEmpty()) builder.setMessage(label("Добавьте первый шаблон.", "Add your first template."));
        else builder.setItems(labels.toArray(new CharSequence[0]), (d, which) -> {
            if (matches(slot, account) && UnigramPremiumSettings.get(slot).enabled) insert.run(texts.get(which));
        });
        fragment.showDialog(builder.create());
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
