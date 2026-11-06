package org.unigram.android.translation;

import android.content.Context;
import org.unigram.android.translation.donor.NekoConfig;
import org.unigram.android.translation.donor.NaConfig;
import org.unigram.android.translation.donor.llm.LlmConfig;
import org.unigram.android.translation.donor.translate.Translator;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

/** Native client entry points for NagramX translation. */
public final class UnigramTranslationBridge {
    private UnigramTranslationBridge() { }

    public static boolean usesTelegramProvider(Context context) {
        return NekoConfig.translationProvider.Int() == Translator.providerTelegram;
    }

    public static boolean handlesManualTranslation(Context context) {
        return !usesTelegramProvider(context);
    }

    public static boolean hasAvailableCloudManualProvider(Context context) {
        return !usesTelegramProvider(context)
                && (NekoConfig.translationProvider.Int() != Translator.providerLLMTranslator
                || LlmConfig.isLLMTranslatorAvailable());
    }

    public static boolean hasAvailableCloudAutomaticProvider(Context context) {
        return NaConfig.INSTANCE.getTelegramUIAutoTranslate().Bool()
                && hasAvailableCloudManualProvider(context);
    }

    public static void requestAutomaticDialogToggle(Context context, int account,
            long dialogId, boolean enable, Runnable onSelected) {
        if (context == null || onSelected == null || account < 0
                || account >= UserConfig.MAX_ACCOUNT_COUNT || dialogId == 0) return;
        if (!enable) UnigramDonorTranslator.cancelDialog(account, dialogId);
        onSelected.run();
    }

    public static boolean revokeAutomaticAccountGrants(Context context, int account) {
        UnigramDonorTranslator.cancelAccount(account);
        return true;
    }

    public static void settingsChanged() {
        Runnable update = () -> {
            UnigramDonorTranslator.cancelAll();
            UnigramTranslationMessages.invalidateAll();
            for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
                if (UserConfig.getInstance(account).isClientActivated()) {
                    MessagesController.getInstance(account).getTranslateController()
                            .onUnigramAutomaticPolicyChanged();
                }
            }
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) update.run();
        else AndroidUtilities.runOnUIThread(update);
    }

    public static UnigramTranslationRequest translateText(int account,
            CharSequence text, java.util.ArrayList<TLRPC.MessageEntity> entities,
            String target, UnigramDonorTranslator.Callback callback) {
        TLRPC.TL_textWithEntities input = new TLRPC.TL_textWithEntities();
        input.text = text == null ? "" : text.toString();
        if (entities != null) input.entities = new java.util.ArrayList<>(entities);
        return UnigramDonorTranslator.request(account, input, target, 0, null, callback);
    }
}
