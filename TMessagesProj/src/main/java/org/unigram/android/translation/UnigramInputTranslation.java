package org.unigram.android.translation;

import static org.telegram.messenger.LocaleController.getString;

import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.view.View;
import java.util.ArrayList;
import java.util.Locale;
import kotlin.Unit;
import org.unigram.android.translation.donor.NaConfig;
import org.unigram.android.translation.donor.llm.LlmConfig;
import org.unigram.android.translation.donor.translate.Translator;
import org.unigram.android.translation.donor.translate.source.LLMTranslator;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.EditTextCaption;
import org.telegram.ui.Components.ItemOptions;

/** Donor compose translation: selection or whole draft, per-chat language and AI context. */
public final class UnigramInputTranslation {
    private UnigramInputTranslation() { }

    public static void addItems(ItemOptions menu, EditTextCaption field,
            ChatActivity chat, int account, long dialog, Runnable close) {
        if (field == null || TextUtils.isEmpty(field.getText())) return;
        if (LlmConfig.isLLMTranslatorAvailable() && !LlmConfig.llmIsDefaultProvider()) {
            addItem(menu, field, chat, account, dialog, Translator.providerLLMTranslator,
                    R.string.TranslateMessageLLM, close);
        }
        addItem(menu, field, chat, account, dialog, 0, R.string.TranslateMessage, close);
    }

    private static void addItem(ItemOptions menu, EditTextCaption field,
            ChatActivity chat, int account, long dialog, int provider, int label, Runnable close) {
        final String language = inputLanguage(account, dialog);
        menu.add(R.drawable.msg_translate, getString(label) + " (" + language.toUpperCase(Locale.ROOT) + ")", () -> {
            close.run();
            translate(field, chat, account, dialog, field.getSelectionStart(), field.getSelectionEnd(),
                    language, provider);
        });
        menu.getLast().setOnLongClickListener(view -> {
            Translator.showTargetLangSelect(view, true, locale -> {
                org.unigram.android.translation.donor.NekoConfig.getPreferences().edit()
                        .putString("translateInputLang_" + account + "_" + dialog, locale.toLanguageTag()).apply();
                close.run();
                translate(field, chat, account, dialog, field.getSelectionStart(), field.getSelectionEnd(),
                        locale.toLanguageTag(), provider);
                return Unit.INSTANCE;
            });
            return true;
        });
    }

    public static String inputLanguage(int account, long dialog) {
        return org.unigram.android.translation.donor.NekoConfig.getPreferences().getString(
                "translateInputLang_" + account + "_" + dialog,
                Translator.getInputTranslateLangForChat(dialog));
    }

    public static void translate(EditTextCaption field, ChatActivity chat, int account, long dialog,
            int selectionStart, int selectionEnd, String language, int provider) {
        if (field.getText() == null || field.getText().length() == 0) return;
        final String draft = field.getText().toString();
        final int start = Math.max(0, Math.min(selectionStart, selectionEnd));
        final int end = Math.min(draft.length(), Math.max(selectionStart, selectionEnd));
        final int from = start == end ? 0 : start;
        final int to = start == end ? draft.length() : end;
        final CharSequence[] source = { field.getText().subSequence(from, to) };
        final TLRPC.TL_textWithEntities text = new TLRPC.TL_textWithEntities();
        text.entities = org.telegram.messenger.MediaDataController.getInstance(account).getEntities(source, true);
        if (text.entities == null) text.entities = new ArrayList<>();
        text.text = source[0].toString();
        final AlertDialog progress = new AlertDialog(field.getContext(), AlertDialog.ALERT_TYPE_SPINNER);
        final UnigramTranslationRequest[] request = { null };
        final View.OnAttachStateChangeListener attached = new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) { }
            public void onViewDetachedFromWindow(View view) {
                if (request[0] != null) request[0].cancel();
                progress.dismiss();
            }
        };
        progress.setOnDismissListener(ignored -> field.removeOnAttachStateChangeListener(attached));
        progress.setOnCancelListener(ignored -> { if (request[0] != null) request[0].cancel(); });
        field.addOnAttachStateChangeListener(attached);
        progress.show();
        String context = null;
        if (chat != null && NaConfig.INSTANCE.getLlmUseContext().Bool()) {
            final StringBuilder builder = new StringBuilder();
            int count = 0;
            for (MessageObject message : chat.getUnigramTranslationContextMessages()) {
                final String value = org.unigram.android.translation.donor.helpers.MessageHelper.getMessagePlainText(message, null);
                if (!TextUtils.isEmpty(value)) {
                    builder.insert(0, value + "\n");
                    if (++count >= LLMTranslator.getContextMessageLimit()) break;
                }
            }
            context = builder.toString();
        }
        request[0] = UnigramDonorTranslator.requestForDialog(account, dialog, text, language, provider, context,
            new UnigramDonorTranslator.Callback() {
                public void onSuccess(TLRPC.TL_textWithEntities translated) {
                    progress.dismiss();
                    if (!field.isAttachedToWindow() || !TextUtils.equals(draft, field.getText())
                            || (chat != null && chat.getDialogId() != dialog)) return;
                    final SpannableStringBuilder result = new SpannableStringBuilder(translated.text);
                    MessageObject.addEntitiesToText(result, translated.entities, false, true, false, false);
                    field.clearComposingText();
                    field.getText().replace(from, to, result);
                    field.setSelection(from + result.length());
                }
                public void onFailure(String message) {
                    progress.dismiss();
                    new AlertDialog.Builder(field.getContext()).setTitle(getString(R.string.TranslateFailed))
                            .setMessage(message).setPositiveButton(getString(R.string.Retry), (d, w) ->
                                translate(field, chat, account, dialog, selectionStart, selectionEnd, language, 0))
                            .setNegativeButton(getString(R.string.Cancel), null).show();
                }
            });
    }
}
