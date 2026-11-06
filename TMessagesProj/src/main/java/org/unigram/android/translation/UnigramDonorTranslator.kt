package org.unigram.android.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import org.unigram.android.translation.donor.NekoConfig
import org.unigram.android.translation.donor.NaConfig
import org.unigram.android.translation.donor.translate.Translator
import org.unigram.android.translation.donor.translate.code2Locale
import org.unigram.android.translation.donor.translate.source.LLMTranslator
import org.unigram.android.translation.donor.utils.AppScope
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC
import java.util.concurrent.ConcurrentHashMap

/** Account and cancellation adapter around the NagramX translator. */
object UnigramDonorTranslator {
    private val currentAccount = ThreadLocal<Int>()
    private val currentDialog = ThreadLocal<Long>()
    private val requestRevision = ThreadLocal<Long>()
    private val requests = ConcurrentHashMap.newKeySet<Job>()
    private val dialogs = ConcurrentHashMap<Job, Pair<Int, Long>>()

    interface Callback {
        fun onSuccess(text: TLRPC.TL_textWithEntities)
        fun onFailure(message: String)
    }

    @JvmStatic fun account(): Int = currentAccount.get() ?: UserConfig.selectedAccount

    @JvmStatic fun cancelAll() {
        requests.toList().forEach { it.cancel() }
    }

    @JvmStatic fun cancelAccount(account: Int) {
        dialogs.entries.toList().filter { it.value.first == account }.forEach { it.key.cancel() }
    }

    suspend fun deliver(action: () -> Unit) {
        val revision = requestRevision.get()
        withContext(Dispatchers.Main) {
            currentCoroutineContext().ensureActive()
            if (revision == null || revision == revision()) action()
        }
    }

    @JvmStatic fun cancelDialog(account: Int, dialog: Long) {
        dialogs.entries.toList().filter { it.value == Pair(account, dialog) }.forEach { it.key.cancel() }
    }

    @JvmStatic fun runForDialog(account: Int, dialog: Long, action: Runnable) {
        val oldAccount = currentAccount.get()
        val oldDialog = currentDialog.get()
        currentAccount.set(account)
        currentDialog.set(dialog)
        try { action.run() } finally {
            currentAccount.set(oldAccount)
            currentDialog.set(oldDialog)
        }
    }

    fun launch(block: suspend CoroutineScope.() -> Unit): Job {
        val account = account()
        val dialog = currentDialog.get() ?: 0L
        val job = AppScope.io.launch(currentAccount.asContextElement(account) + currentDialog.asContextElement(dialog) + requestRevision.asContextElement(revision()), block = block)
        requests.add(job)
        dialogs[job] = Pair(account, dialog)
        job.invokeOnCompletion { requests.remove(job); dialogs.remove(job) }
        return job
    }

    @JvmStatic fun requestForDialog(
        account: Int, dialog: Long, source: TLRPC.TL_textWithEntities,
        target: String, provider: Int, context: String?, callback: Callback
    ): UnigramTranslationRequest {
        var result: UnigramTranslationRequest? = null
        runForDialog(account, dialog) { result = request(account, source, target, provider, context, callback) }
        return result!!
    }

    @JvmStatic fun request(
        account: Int,
        source: TLRPC.TL_textWithEntities,
        target: String,
        provider: Int,
        context: String?,
        callback: Callback
    ): UnigramTranslationRequest {
        val text = source.text ?: ""
        val entities = ArrayList(source.entities)
        val revision = revision()
        val selected = if (provider == 0) NekoConfig.translationProvider.Int() else provider
        val dialog = currentDialog.get() ?: 0L
        val job = AppScope.io.launch(currentAccount.asContextElement(account) + currentDialog.asContextElement(dialog) + requestRevision.asContextElement(revision)) {
            try {
                val translated = LLMTranslator.withTranslationContext(context) {
                    Translator.translate(target.code2Locale, text, entities, selected)
                }
                withContext(Dispatchers.Main) {
                    if (revision == revision()) callback.onSuccess(translated)
                    else callback.onFailure("Translation settings changed")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    callback.onFailure(error.message ?: "Translation failed")
                }
            }
        }
        requests.add(job)
        dialogs[job] = Pair(account, dialog)
        job.invokeOnCompletion { requests.remove(job); dialogs.remove(job) }
        return object : UnigramTranslationRequest {
            override fun cancel() { job.cancel() }
        }
    }

    @JvmStatic fun revision(): Long = NekoConfig.getPreferences().getLong("revision", 0)

    @JvmStatic fun articleProvider(): Int =
        if (NaConfig.enableSeparateArticleTranslator.Bool()) NaConfig.articleTranslationProvider.Int()
        else NekoConfig.translationProvider.Int()
}
