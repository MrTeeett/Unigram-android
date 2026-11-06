package org.unigram.android.transcription;

final class LocalWhisperNative {
    static {
        System.loadLibrary("unigram_whisper");
    }

    private LocalWhisperNative() {
    }

    static native long nativeCreate(String modelPath, boolean flashAttention, boolean gguf) throws Exception;

    static native void nativeFree(long contextPointer);

    static native String nativeTranscribe(long contextPointer, short[] pcm16, int sampleCount, String language,
                                         int threadCount, int quality, java.util.concurrent.atomic.AtomicBoolean cancelled);
}
