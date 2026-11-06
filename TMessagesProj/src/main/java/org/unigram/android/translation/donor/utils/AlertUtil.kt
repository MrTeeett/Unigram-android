package org.unigram.android.translation.donor.utils

import android.content.Context
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.unigram.android.translation.donor.NekoConfig
import org.unigram.android.translation.donor.translate.Translator
import org.unigram.android.translation.donor.ui.PopupBuilder
import java.util.concurrent.atomic.AtomicReference

/** Translation dialogs adapted from the pinned NagramX donor. */
object AlertUtil {
    @JvmOverloads
    @JvmStatic
    fun showProgress(ctx: Context, text: String = getString(R.string.Loading)): AlertDialog {
        return AlertDialog.Builder(ctx, AlertDialog.ALERT_TYPE_MESSAGE, null).apply {
            setMessage(text)
        }.create()
    }

    @JvmStatic
    fun showTransFailedDialog(ctx: Context, noRetry: Boolean, message: String, retryRunnable: Runnable) = AndroidUtilities.runOnUIThread {
        ctx.setTheme(R.style.Theme_TMessages)
        val reference = AtomicReference<AlertDialog>()

        val builder = AlertDialog.Builder(ctx)
        builder.setTitle(getString(R.string.TranslateFailed))
        builder.setMessage(message)

        builder.setNeutralButton(getString(R.string.ChangeTranslateProvider)) { _, _ ->
            val view = reference.get().getButton(AlertDialog.BUTTON_NEUTRAL)
            val popup = PopupBuilder(view, true)
            val providers = listOf(
                ProviderInfo(Translator.providerGoogle, R.string.ProviderGoogleTranslate),
                ProviderInfo(Translator.providerYandex, R.string.ProviderYandexTranslate),
                ProviderInfo(Translator.providerLingo, R.string.ProviderLingocloud),
                ProviderInfo(Translator.providerMicrosoft, R.string.ProviderMicrosoftTranslator),
                ProviderInfo(Translator.providerRealMicrosoft, R.string.ProviderRealMicrosoftTranslator),
                ProviderInfo(Translator.providerDeepL, R.string.ProviderDeepLTranslate),
                ProviderInfo(Translator.providerTelegram, R.string.ProviderTelegramAPI),
                ProviderInfo(Translator.providerTranSmart, R.string.ProviderTranSmartTranslate),
                ProviderInfo(Translator.providerLLMTranslator, R.string.ProviderLLMTranslator)
            )
            val itemNames = providers.map { getString(it.nameResId) }
            popup.setItems(itemNames.toTypedArray()) { index, _ ->
                reference.get().dismiss()
                NekoConfig.translationProvider.setConfigInt(providers[index].providerConstant)
                retryRunnable.run()
            }
            popup.show()
        }

        if (noRetry) {
            builder.setPositiveButton(getString(R.string.Cancel)) { _, _ ->
                reference.get().dismiss()
            }
        } else {
            builder.setPositiveButton(getString(R.string.Retry)) { _, _ ->
                reference.get().dismiss()
                retryRunnable.run()
            }
            builder.setNegativeButton(getString(R.string.Cancel)) { _, _ ->
                reference.get().dismiss()
            }
        }

        reference.set(builder.create().apply {
            setDismissDialogByButtons(false)
            show()
        })
    }

    private data class ProviderInfo(
        val providerConstant: Int,
        val nameResId: Int
    )
}
