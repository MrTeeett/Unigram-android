package org.unigram.android.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.unigram.android.translation.donor.translate.Translator
import org.unigram.android.translation.donor.translate.code2Locale
import org.telegram.tgnet.NativeByteBuffer
import org.telegram.tgnet.TLObject
import org.telegram.tgnet.tl.TL_iv
import org.telegram.tlgen.*;
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap

/** Translates a copy, so closing the preview never changes the original message. */
object UnigramRichTranslation {
    interface Callback {
        fun onSuccess(message: TLGen_RichMessage)
        fun onFailure()
    }

    @JvmStatic fun request(account: Int, source: TLGen_RichMessage, target: String, callback: Callback): UnigramTranslationRequest {
        var request: UnigramTranslationRequest? = null
        UnigramDonorTranslator.runForDialog(account, 0) {
            val job = UnigramDonorTranslator.launch {
                try {
                    val buffer = NativeByteBuffer(source.objectSize)
                    val copy = try {
                        source.serializeToStream(buffer)
                        buffer.rewind()
                        TLGen_RichMessage.TLdeserialize(buffer, buffer.readInt32(true), true)
                    } finally { buffer.reuse() }
                    val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
                    val leaves = ArrayList<TL_iv.textPlain>()
                    fun collect(value: Any?) {
                        if (value == null || !visited.add(value)) return
                        when (value) {
                            is TL_iv.textPlain -> if (value.text.isNotBlank()) leaves.add(value)
                            is TL_iv.pageBlockPreformatted, is TL_iv.textFixed -> return
                            is Iterable<*> -> value.forEach(::collect)
                            is TLObject -> value.javaClass.fields.filter { !Modifier.isStatic(it.modifiers) }
                                .forEach { field -> collect(field.get(value)) }
                        }
                    }
                    collect(copy)
                    val translated = HashMap<String, String>()
                    for (leaf in leaves) {
                        currentCoroutineContext().ensureActive()
                        leaf.text = translated.getOrPut(leaf.text) {
                            Translator.translate(target.code2Locale, leaf.text, 1)
                        }
                    }
                    UnigramDonorTranslator.deliver { callback.onSuccess(copy) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    UnigramDonorTranslator.deliver { callback.onFailure() }
                }
            }
            request = object : UnigramTranslationRequest { override fun cancel() { job.cancel() } }
        }
        return checkNotNull(request)
    }
}
