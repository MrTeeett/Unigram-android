package org.unigram.android.transcription;

import static org.telegram.messenger.LocaleController.getString;

import android.content.SharedPreferences;
import android.os.SystemClock;

import androidx.annotation.NonNull;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CancellationException;

import org.unigram.android.settings.UnigramChatSettings;

/** Strictly local transcription backend. It never performs network requests. */
public final class LocalWhisperTranscriber {
    private static final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "local-whisper-transcription");
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    // All native context access, including delayed release, is confined to executor.
    private static long context;
    private static String loadedModelId;
    private static long loadedModelModified;
    private static boolean loadedFlashAttention;
    private static long lastUsedAt;
    private static ScheduledFuture<?> idleUnload;
    private static final SharedPreferences.OnSharedPreferenceChangeListener settingsListener = (preferences, key) -> {
        if (key == null || "LocalTranscriptionIdleTimeout".equals(key) || "LocalTranscriptionModel".equals(key)
                || "TranscribeProvider".equals(key)) {
            executor.execute(LocalWhisperTranscriber::scheduleUnload);
        }
    };
    private static final NotificationCenter.NotificationCenterDelegate logoutListener = (id, account, args) -> unload();

    static {
        UnigramChatSettings.addChangeListener(settingsListener);
        for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
            NotificationCenter.getInstance(account).addObserver(logoutListener, NotificationCenter.appDidLogout);
        }
        ApplicationLoader.applicationContext.registerComponentCallbacks(new android.content.ComponentCallbacks2() {
            @Override
            public void onTrimMemory(int level) {
                if (level == TRIM_MEMORY_UI_HIDDEN) {
                    executor.execute(() -> {
                        if (ApplicationLoader.mainInterfacePaused) releaseContext();
                    });
                    return;
                }
                if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL
                        || level >= TRIM_MEMORY_BACKGROUND) unload();
            }

            @Override
            public void onLowMemory() {
                unload();
            }

            @Override
            public void onConfigurationChanged(android.content.res.Configuration configuration) {
            }
        });
    }

    private LocalWhisperTranscriber() {
    }

    public static void transcribe(@NonNull String path, AtomicBoolean cancelled, @NonNull BiConsumer<String, Exception> callback) {
        WhisperModelManager modelManager = WhisperModelManager.getInstance();
        WhisperModelManager.Model model = modelManager.getSelectedModel();
        File modelFile = modelManager.getModelFile(model);
        if (!modelManager.isSupportedOnDevice(model)) {
            callback.accept(null, new IllegalStateException(getString(R.string.LocalTranscriptionModelRequires64Bit)));
            return;
        }
        if (!modelManager.isInstalled(model)) {
            callback.accept(null, new IllegalStateException(getString(R.string.LocalTranscriptionModelNotInstalled)));
            return;
        }

        String language = getLanguage();
        int threads = getThreadCount();
        int quality = UnigramChatSettings.integer("LocalTranscriptionQuality");
        boolean flashAttention = UnigramChatSettings.bool("LocalTranscriptionFlashAttention");
        executor.execute(() -> {
            // Recheck elapsed time after device sleep before reusing a warm model.
            scheduleUnload();
            cancelIdleUnload();
            boolean succeeded = false;
            try {
                if (cancelled.get()) throw new CancellationException();
                modelManager.requireVerifiedModel(model);
                if (!model.id.equals(loadedModelId) || loadedModelModified != modelFile.lastModified()
                        || loadedFlashAttention != flashAttention) {
                    releaseContext();
                }
                if (cancelled.get()) throw new CancellationException();
                LocalAudioDecoder.Audio audio;
                try {
                    audio = LocalAudioDecoder.decode(path, getMaxAudioSeconds(model), cancelled);
                } catch (IllegalArgumentException e) {
                    throw e;
                } catch (Exception e) {
                    throw new Exception(getString(R.string.LocalTranscriptionAudioDecodeError), e);
                }
                if (cancelled.get()) throw new CancellationException();
                try {
                    if (context == 0L) {
                        context = LocalWhisperNative.nativeCreate(modelFile.getAbsolutePath(), flashAttention, model.gguf);
                        loadedModelId = model.id;
                        loadedModelModified = modelFile.lastModified();
                        loadedFlashAttention = flashAttention;
                    }
                } catch (Exception e) {
                    throw new Exception(getString(R.string.LocalTranscriptionModelLoadError), e);
                }
                if (context == 0L) {
                    throw new IllegalStateException(getString(R.string.LocalTranscriptionModelLoadError));
                }
                String text;
                try {
                    text = LocalWhisperNative.nativeTranscribe(
                            context,
                            audio.samples,
                            audio.count,
                            language,
                            threads,
                            quality,
                            cancelled
                    );
                } catch (IllegalArgumentException e) {
                    throw new Exception(getString(R.string.LocalTranscriptionLanguageInvalid), e);
                } catch (Exception e) {
                    throw new Exception(getString(R.string.LocalTranscriptionNativeError), e);
                }
                if (cancelled.get()) throw new CancellationException();
                if (text == null || text.trim().isEmpty()) {
                    throw new IllegalStateException(getString(R.string.LocalTranscriptionEmptyResult));
                }
                succeeded = true;
                callback.accept(text.trim(), null);
            } catch (Exception e) {
                callback.accept(null, e);
            } catch (LinkageError e) {
                FileLog.e("Local Whisper native library failed to load", e);
                callback.accept(null, new Exception(getString(R.string.LocalTranscriptionNativeError), e));
            } catch (OutOfMemoryError e) {
                FileLog.e("Not enough memory for local Whisper transcription", e);
                callback.accept(null, new Exception(getString(R.string.LocalTranscriptionNotEnoughMemory), e));
            } finally {
                if (succeeded && !cancelled.get()) {
                    lastUsedAt = SystemClock.elapsedRealtime();
                    scheduleUnload();
                } else {
                    releaseContext();
                }
            }
        });
    }

    public static void unload() {
        executor.execute(LocalWhisperTranscriber::releaseContext);
    }

    public static void invalidateModel(String modelId) {
        executor.execute(() -> {
            if (modelId.equals(loadedModelId)) releaseContext();
        });
    }

    private static void cancelIdleUnload() {
        if (idleUnload != null) {
            idleUnload.cancel(false);
            idleUnload = null;
        }
    }

    private static void scheduleUnload() {
        cancelIdleUnload();
        if (context == 0L) return;
        WhisperModelManager manager = WhisperModelManager.getInstance();
        WhisperModelManager.Model selected = manager.getSelectedModel();
        long remaining = UnigramChatSettings.integer("LocalTranscriptionIdleTimeout") * 1000L
                - (SystemClock.elapsedRealtime() - lastUsedAt);
        if (remaining <= 0 || UnigramChatSettings.integer("TranscribeProvider") != 5
                || !selected.id.equals(loadedModelId) || !manager.isInstalled(selected)) {
            releaseContext();
        } else {
            idleUnload = executor.schedule(LocalWhisperTranscriber::scheduleUnload, remaining, TimeUnit.MILLISECONDS);
        }
    }

    private static void releaseContext() {
        cancelIdleUnload();
        long previous = context;
        context = 0L;
        loadedModelId = null;
        loadedModelModified = 0;
        if (previous != 0L) {
            try {
                LocalWhisperNative.nativeFree(previous);
            } catch (LinkageError e) {
                FileLog.e("Unable to release local Whisper context", e);
            }
        }
    }

    @NonNull
    private static String getLanguage() {
        String language = UnigramChatSettings.text("LocalTranscriptionLanguage");
        if (language == null) {
            return "auto";
        }
        language = language.trim().toLowerCase(Locale.US);
        if (language.isEmpty()) {
            return "auto";
        }
        return language;
    }

    private static int getThreadCount() {
        int available = Math.max(1, Runtime.getRuntime().availableProcessors());
        int requested = UnigramChatSettings.integer("LocalTranscriptionThreads");
        return requested == 0 ? Math.max(1, Math.min(4, available - 1))
                : Math.max(1, Math.min(requested, Math.min(16, available)));
    }

    private static int getMaxAudioSeconds(@NonNull WhisperModelManager.Model model) {
        boolean is64Bit = android.os.Build.VERSION.SDK_INT >= 23 && android.os.Process.is64Bit();
        return is64Bit ? model.maxSeconds64 : model.maxSeconds32;
    }

}
