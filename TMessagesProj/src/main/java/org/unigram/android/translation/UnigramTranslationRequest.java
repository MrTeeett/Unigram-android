package org.unigram.android.translation;

/** A cancellable translation operation, including a pending consent dialog. */
public interface UnigramTranslationRequest {
    void cancel();
}
