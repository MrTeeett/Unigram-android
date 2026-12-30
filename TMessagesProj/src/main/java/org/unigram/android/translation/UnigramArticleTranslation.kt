package org.unigram.android.translation

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.unigram.android.translation.donor.parts.RichMessageTransHelper
import org.unigram.android.translation.donor.translate.Translator
import org.unigram.android.translation.donor.utils.AlertUtil
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_iv
import org.telegram.tlgen.*;
import org.telegram.ui.ArticleViewer
import java.util.WeakHashMap

/** Nagram Instant View translation with cache and cancellation scoped to each page. */
object UnigramArticleTranslation {
    private class State(val revision: Long) {
        var enabled = false
        val texts = HashMap<String, String>()
        var job: Job? = null
    }
    private val states = WeakHashMap<TLGen_WebPage, State>()

    @JvmStatic fun isEnabled(page: TLGen_WebPage?): Boolean =
        states[page]?.let { it.enabled && it.revision == UnigramDonorTranslator.revision() } == true

    @JvmStatic fun cancel(page: TLGen_WebPage?) {
        states[page]?.let { state ->
            if (state.job?.isActive == true) state.enabled = false
            state.job?.cancel()
            state.job = null
        }
    }

    @JvmStatic fun textFor(page: TLGen_WebPage?, original: String?): String? {
        val state = states[page]
        return if (state?.enabled == true && state.revision == UnigramDonorTranslator.revision())
            state.texts[original] ?: original else original
    }

    @JvmStatic fun toggle(viewer: ArticleViewer, context: Context, account: Int,
            page: TLGen_WebPage?, blocks: List<Any>) {
        if (page == null) return
        val revision = UnigramDonorTranslator.revision()
        val state = states[page]?.takeIf { it.revision == revision }
            ?: State(revision).also { states[page]?.job?.cancel(); states[page] = it }
        if (state.enabled) {
            state.enabled = false
            state.job?.cancel()
            viewer.updateUnigramArticleTranslation(page, false)
            return
        }
        val texts = LinkedHashSet<String>()
        fun collect(text: TL_iv.RichText) {
            when (text) {
                is TL_iv.textPlain -> if (text.text.isNotBlank()) texts.add(text.text)
                is TL_iv.textConcat -> text.texts.forEach(::collect)
                is TL_iv.textBold -> collect(text.text)
                is TL_iv.textItalic -> collect(text.text)
                is TL_iv.textUnderline -> collect(text.text)
                is TL_iv.textStrike -> collect(text.text)
                is TL_iv.textFixed -> collect(text.text)
                is TL_iv.textUrl -> collect(text.text)
                is TL_iv.textEmail -> collect(text.text)
                is TL_iv.textPhone -> collect(text.text)
                is TL_iv.textMarked -> collect(text.text)
                is TL_iv.textSubscript -> collect(text.text)
                is TL_iv.textSuperscript -> collect(text.text)
                is TL_iv.textAnchor -> collect(text.text)
            }
        }
        blocks.forEach { if (it is TL_iv.RichText) collect(it) else if (it is String && it.isNotBlank()) texts.add(it) }
        val progress = AlertUtil.showProgress(context)
        state.enabled = true
        viewer.updateUnigramArticleTranslation(page, true)
        progress.show()
        UnigramDonorTranslator.runForDialog(account, 0) {
            state.job = UnigramDonorTranslator.launch {
                try {
                    for (text in texts) {
                        val cached = withContext(Dispatchers.Main) { state.texts.containsKey(text) }
                        if (cached) continue
                        val result = Translator.translateArticle(text)
                        withContext(Dispatchers.Main) {
                            state.texts[text] = result
                            progress.setMessage("${state.texts.size} / ${texts.size}")
                            viewer.updateUnigramArticleTranslation(page, true)
                        }
                    }
                    withContext(Dispatchers.Main) { progress.dismiss() }
                } catch (cancelled: CancellationException) {
                    org.telegram.messenger.AndroidUtilities.runOnUIThread { progress.dismiss() }
                    throw cancelled
                } catch (error: Exception) {
                    withContext(Dispatchers.Main) {
                        progress.dismiss()
                        state.enabled = false
                        viewer.updateUnigramArticleTranslation(page, false)
                        AlertUtil.showTransFailedDialog(context, error is UnsupportedOperationException,
                            error.message ?: error.javaClass.simpleName) { toggle(viewer, context, account, page, blocks) }
                    }
                }
            }
        }
        progress.setOnCancelListener {
            state.enabled = false
            state.job?.cancel()
            viewer.updateUnigramArticleTranslation(page, false)
        }
    }
}
