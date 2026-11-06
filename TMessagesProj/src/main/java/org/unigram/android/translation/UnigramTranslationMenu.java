package org.unigram.android.translation;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;
import org.unigram.android.translation.donor.NekoConfig;
import org.unigram.android.translation.donor.llm.LlmConfig;
import org.unigram.android.translation.donor.parts.MessageTransKt;
import org.unigram.android.translation.donor.translate.Translator;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.ItemOptions;

/** Nagram's inline Translate action, target-language hold and provider submenu. */
public final class UnigramTranslationMenu {
    private UnigramTranslationMenu() { }

    public static void bind(ChatActivity chat, ActionBarMenuSubItem cell,
            List<MessageObject> selected, Runnable close) {
        final ArrayList<MessageObject> messages = new ArrayList<>(selected);
        cell.setVisibility(NekoConfig.showTranslate.Bool() ? View.VISIBLE : View.GONE);
        cell.setOnClickListener(view -> {
            MessageTransKt.translateMessages(chat, messages);
            close.run();
        });
        cell.setOnLongClickListener(view -> {
            Translator.showTargetLangSelect(view, locale -> {
                MessageTransKt.translateMessages(chat, locale, 0, messages);
                close.run();
                return Unit.INSTANCE;
            });
            return true;
        });
        cell.setRightIcon(R.drawable.msg_arrowright);
        cell.getRightIcon().setOnClickListener(view -> {
            ItemOptions popup = ItemOptions.makeOptions(chat, cell);
            if (LlmConfig.isLLMTranslatorAvailable() && !LlmConfig.llmIsDefaultProvider()) {
                popup.add(R.drawable.msg_translate, getString(R.string.TranslateMessageLLM), () -> {
                    MessageTransKt.translateMessages(chat, org.telegram.messenger.LocaleController.getInstance().getCurrentLocale(), Translator.providerLLMTranslator, messages);
                    close.run();
                });
            }
            popup.add(R.drawable.msg_replace, getString(R.string.ChangeTranslateProvider), () ->
                Translator.showProviderSelect(cell, provider -> {
                    MessageTransKt.translateMessages(chat,
                            java.util.Locale.forLanguageTag(NekoConfig.translateToLang.String().isEmpty()
                                ? org.telegram.messenger.LocaleController.getInstance().getCurrentLocale().toLanguageTag()
                                : NekoConfig.translateToLang.String()), provider, messages);
                    close.run();
                    return Unit.INSTANCE;
                }));
            popup.show();
        });
    }
}
