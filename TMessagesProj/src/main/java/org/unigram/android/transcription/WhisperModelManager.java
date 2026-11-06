package org.unigram.android.transcription;

import static org.telegram.messenger.LocaleController.getString;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import org.unigram.android.settings.UnigramChatSettings;

/**
 * Owns the fixed, auditable catalog of local recognition models and their lifecycle.
 * Model weights are downloaded only after an explicit user action.
 */
public final class WhisperModelManager {
    public static final Model TINY_Q5 = WhisperModelCatalog.TINY_Q5;
    public static final Model BASE_Q5 = WhisperModelCatalog.BASE_Q5;
    public static final Model SMALL_Q5 = WhisperModelCatalog.SMALL_Q5;
    public static final Model LARGE_V3_TURBO_Q5 = WhisperModelCatalog.LARGE_V3_TURBO_Q5;
    public static final List<Model> MODELS = WhisperModelCatalog.MODELS;

    private static volatile WhisperModelManager instance;

    private final File modelsDirectory;
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "whisper-model-download");
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private final ConcurrentHashMap<String, DownloadTask> downloads = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, VerifiedModel> verifiedModels = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private WhisperModelManager() {
        modelsDirectory = new File(ApplicationLoader.applicationContext.getNoBackupFilesDir(), "transcription/models");
    }

    public static WhisperModelManager getInstance() {
        WhisperModelManager local = instance;
        if (local == null) {
            synchronized (WhisperModelManager.class) {
                local = instance;
                if (local == null) {
                    local = new WhisperModelManager();
                    instance = local;
                }
            }
        }
        return local;
    }

    public void addListener(@NonNull Listener listener) {
        listeners.addIfAbsent(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    @NonNull
    public Model getSelectedModel() {
        String selectedId = UnigramChatSettings.text("LocalTranscriptionModel");
        Model selected = findModel(selectedId);
        return selected != null ? selected : BASE_Q5;
    }

    @Nullable
    public Model findModel(@Nullable String id) {
        if (id == null) {
            return null;
        }
        for (Model model : MODELS) {
            if (model.id.equals(id)) {
                return model;
            }
        }
        return null;
    }

    public void selectModel(@NonNull Model model) {
        if (!isSupportedOnDevice(model) || !isInstalled(model)) {
            return;
        }
        UnigramChatSettings.set("LocalTranscriptionModel", model.id);
        notifyListeners(model, null);
    }

    public boolean isSupportedOnDevice(@NonNull Model model) {
        return !model.requires64Bit || is64BitProcess();
    }

    private static boolean is64BitProcess() {
        return android.os.Build.VERSION.SDK_INT >= 23 && android.os.Process.is64Bit();
    }

    @NonNull
    public Model getRecommendedModel() {
        return is64BitProcess() ? WhisperModelCatalog.RECOMMENDED_64 : WhisperModelCatalog.RECOMMENDED_32;
    }

    @NonNull
    public String getModelName(@NonNull Model model) {
        return model == getRecommendedModel()
                ? model.displayName + " · " + getString(R.string.LocalTranscriptionRecommended) : model.displayName;
    }

    @NonNull
    public List<Model> getModelChoices() {
        return is64BitProcess() ? WhisperModelCatalog.CHOICES_64 : WhisperModelCatalog.CHOICES_32;
    }

    @NonNull
    public List<Model> getOtherModels() {
        List<Model> choices = getModelChoices();
        Model selected = getSelectedModel();
        ArrayList<Model> result = new ArrayList<>();
        for (Model model : MODELS) {
            if (!choices.contains(model) && (model == selected || isInstalled(model)
                    || isDownloading(model) || hasPartialDownload(model))) {
                result.add(model);
            }
        }
        return result;
    }

    @NonNull
    public File getModelFile(@NonNull Model model) {
        return new File(modelsDirectory, model.fileName);
    }

    @NonNull
    private File getPartialFile(@NonNull Model model) {
        return new File(modelsDirectory, model.fileName + ".part");
    }

    public boolean isInstalled(@NonNull Model model) {
        File file = getModelFile(model);
        boolean installed = file.isFile() && file.length() == model.sizeBytes;
        if (!installed) {
            verifiedModels.remove(model.id);
        }
        return installed;
    }

    public boolean isDownloading(@NonNull Model model) {
        return downloads.containsKey(model.id);
    }

    public long getDownloadedBytes(@NonNull Model model) {
        DownloadTask task = downloads.get(model.id);
        if (task != null) {
            return task.downloadedBytes;
        }
        File partial = getPartialFile(model);
        return partial.isFile() ? partial.length() : 0L;
    }

    public boolean hasPartialDownload(@NonNull Model model) {
        File partial = getPartialFile(model);
        return partial.isFile() && partial.length() > 0L;
    }

    public float getProgress(@NonNull Model model) {
        if (model.sizeBytes <= 0) {
            return 0f;
        }
        return Math.min(1f, getDownloadedBytes(model) / (float) model.sizeBytes);
    }

    @Nullable
    public DownloadProgress getDownloadProgress(@NonNull Model model) {
        DownloadTask task = downloads.get(model.id);
        if (task == null) {
            long bytes = Math.min(model.sizeBytes, getDownloadedBytes(model));
            return bytes > 0 && !isInstalled(model)
                    ? new DownloadProgress(bytes, 0, -1, DownloadPhase.PAUSED) : null;
        }
        synchronized (task) {
            long bytes = Math.min(model.sizeBytes, task.downloadedBytes);
            long now = SystemClock.elapsedRealtime();
            DownloadPhase phase = task.cancelled ? DownloadPhase.PAUSING
                    : task.verifying ? DownloadPhase.VERIFYING
                    : task.startedAt == 0 ? DownloadPhase.CONNECTING
                    : now - task.lastDataAt >= 5000 ? DownloadPhase.WAITING
                    : DownloadPhase.DOWNLOADING;
            long elapsed = now - task.startedAt;
            long speed = phase == DownloadPhase.DOWNLOADING && elapsed >= 1000
                    ? Math.max(0, bytes - task.initialBytes) * 1000 / elapsed : 0;
            long remaining = speed > 0 ? (model.sizeBytes - bytes + speed - 1) / speed : -1;
            return new DownloadProgress(bytes, speed, remaining, phase);
        }
    }

    public synchronized void download(@NonNull Model model) {
        if (!isSupportedOnDevice(model)) {
            notifyListeners(model, new IOException(getString(R.string.LocalTranscriptionModelRequires64Bit)));
            return;
        }
        if (isInstalled(model) || downloads.containsKey(model.id)) {
            return;
        }
        if (!downloads.isEmpty()) {
            notifyListeners(model, new IOException(getString(R.string.LocalTranscriptionAnotherDownloadActive)));
            return;
        }
        if (!modelsDirectory.exists() && !modelsDirectory.mkdirs()) {
            notifyListeners(model, new IOException(getString(R.string.LocalTranscriptionModelDirectoryError)));
            return;
        }
        long partialBytes = getPartialFile(model).isFile() ? getPartialFile(model).length() : 0L;
        if (partialBytes > model.sizeBytes) {
            partialBytes = 0L;
        }
        long requiredBytes = model.sizeBytes - partialBytes + 8L * 1024L * 1024L;
        if (modelsDirectory.getUsableSpace() < requiredBytes) {
            notifyListeners(model, new IOException(getString(R.string.LocalTranscriptionNotEnoughSpace)));
            return;
        }

        DownloadTask task = new DownloadTask();
        task.downloadedBytes = partialBytes;
        DownloadTask previous = downloads.putIfAbsent(model.id, task);
        if (previous != null) {
            return;
        }
        notifyListeners(model, null);
        downloadExecutor.execute(() -> runDownload(model, task));
    }

    public void pauseDownload(@NonNull Model model) {
        DownloadTask task = downloads.get(model.id);
        if (task == null) {
            return;
        }
        Call call;
        synchronized (task) {
            task.cancelled = true;
            call = task.call;
        }
        if (call != null) {
            call.cancel();
        }
        notifyListeners(model, null);
    }

    public void delete(@NonNull Model model) {
        LocalWhisperTranscriber.invalidateModel(model.id);
        DownloadTask task = downloads.get(model.id);
        Call call = null;
        if (task != null) {
            synchronized (task) {
                task.cancelled = true;
                task.deleteRequested = true;
                call = task.call;
            }
        }
        if (call != null) {
            call.cancel();
        }

        Exception error = null;
        verifiedModels.remove(model.id);
        File modelFile = getModelFile(model);
        File partialFile = getPartialFile(model);
        if (modelFile.exists() && !modelFile.delete()) {
            FileLog.e("Unable to delete local transcription model: " + modelFile);
            error = new IOException(getString(R.string.LocalTranscriptionDeleteError));
        }
        if (partialFile.exists() && !partialFile.delete()) {
            FileLog.e("Unable to delete partial local transcription model: " + partialFile);
            error = new IOException(getString(R.string.LocalTranscriptionDeleteError));
        }
        notifyListeners(model, error);
    }

    /**
     * Verifies a model again before its first use in this process. The cache is
     * tied to the file size and mtime, so a replaced or modified file is hashed
     * again. Invalid same-size files are removed instead of being passed to the
     * native inference engine.
     */
    public void requireVerifiedModel(@NonNull Model model) throws IOException {
        if (!isSupportedOnDevice(model)) {
            throw new IOException(getString(R.string.LocalTranscriptionModelRequires64Bit));
        }
        File file = getModelFile(model);
        if (!file.isFile() || file.length() != model.sizeBytes) {
            verifiedModels.remove(model.id);
            throw new IOException(getString(R.string.LocalTranscriptionModelNotInstalled));
        }

        long lastModified = file.lastModified();
        VerifiedModel cached = verifiedModels.get(model.id);
        if (cached != null && cached.sizeBytes == file.length() && cached.lastModified == lastModified) {
            return;
        }

        String actualSha256;
        try {
            actualSha256 = sha256(file);
        } catch (Exception e) {
            throw new IOException(getString(R.string.LocalTranscriptionModelLoadError), e);
        }
        if (!model.sha256.equalsIgnoreCase(actualSha256)) {
            verifiedModels.remove(model.id);
            if (!file.delete()) {
                FileLog.e("Unable to delete invalid local transcription model: " + file);
            }
            throw new IOException(getString(R.string.LocalTranscriptionModelChecksumMismatch));
        }
        verifiedModels.put(model.id, new VerifiedModel(file.length(), lastModified));
    }

    private void runDownload(@NonNull Model model, @NonNull DownloadTask task) {
        Exception error = null;
        File partial = getPartialFile(model);
        boolean discardPartial = false;
        try {
            long existingBytes = partial.isFile() ? partial.length() : 0L;
            if (existingBytes > model.sizeBytes) {
                if (!partial.delete()) {
                    throw new IOException("Unable to reset invalid partial model file");
                }
                existingBytes = 0L;
            }
            task.downloadedBytes = existingBytes;
            if (existingBytes == model.sizeBytes) {
                finishInstallation(model, partial, task);
                return;
            }

            Request.Builder requestBuilder = new Request.Builder()
                    .url(model.downloadUrl)
                    .header("Accept", "application/octet-stream")
                    .header("Accept-Encoding", "identity");
            if (existingBytes > 0L) {
                requestBuilder.header("Range", "bytes=" + existingBytes + "-");
            }

            OkHttpClient downloadClient = ModelDownloadClient.create();
            Call call = downloadClient.newCall(requestBuilder.build());
            synchronized (task) {
                if (task.cancelled) {
                    return;
                }
                task.call = call;
            }
            try (Response response = call.execute()) {
                if (task.cancelled) {
                    return;
                }
                if (response.code() == 416 && existingBytes == model.sizeBytes) {
                    finishInstallation(model, partial, task);
                    return;
                }
                if (!response.isSuccessful()) {
                    throw new IOException("HTTP " + response.code() + " " + response.message());
                }

                ResponseBody body = response.body();
                if (body == null) {
                    throw new IOException("Empty model response");
                }

                if (response.code() != 200 && response.code() != 206) {
                    throw new IOException("Unexpected download status");
                }
                boolean append = response.code() == 206;
                if (append && !isExpectedContentRange(response.header("Content-Range"), existingBytes, model.sizeBytes)) {
                    discardPartial = true;
                    throw new ProtocolException("Unexpected Content-Range for resumed model download");
                }
                if (!append) {
                    existingBytes = 0L;
                    task.downloadedBytes = 0L;
                }

                long responseBytes = body.contentLength();
                long maximumResponseBytes = model.sizeBytes - existingBytes;
                if (responseBytes > maximumResponseBytes) {
                    discardPartial = true;
                    throw new IOException(getString(R.string.LocalTranscriptionModelSizeMismatch));
                }

                synchronized (task) {
                    task.initialBytes = existingBytes;
                    task.startedAt = task.lastDataAt = SystemClock.elapsedRealtime();
                }
                try (InputStream input = new BufferedInputStream(body.byteStream());
                     BufferedOutputStream output = new BufferedOutputStream(new FileOutputStream(partial, append))) {
                    byte[] buffer = new byte[128 * 1024];
                    long lastNotificationTime = 0L;
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (task.cancelled) {
                            return;
                        }
                        if (task.downloadedBytes > model.sizeBytes - read) {
                            discardPartial = true;
                            throw new IOException(getString(R.string.LocalTranscriptionModelSizeMismatch));
                        }
                        output.write(buffer, 0, read);
                        synchronized (task) {
                            task.downloadedBytes += read;
                            task.lastDataAt = SystemClock.elapsedRealtime();
                        }
                        long now = System.nanoTime();
                        if (now - lastNotificationTime >= TimeUnit.MILLISECONDS.toNanos(500)) {
                            lastNotificationTime = now;
                            notifyListeners(model, null);
                        }
                    }
                }

                if (task.downloadedBytes != model.sizeBytes || partial.length() != model.sizeBytes) {
                    throw new IOException(getString(R.string.LocalTranscriptionModelSizeMismatch));
                }
                finishInstallation(model, partial, task);
            }
        } catch (Exception e) {
            if (!task.cancelled) {
                error = new IOException(getString(e instanceof ModelDownloadClient.RouteException
                        ? R.string.LocalTranscriptionProxyError : R.string.LocalTranscriptionDownloadError));
            }
        } finally {
            if ((discardPartial || task.deleteRequested) && partial.exists() && !partial.delete()) {
                FileLog.e("Unable to delete invalid or cancelled partial transcription model: " + partial);
                if (task.deleteRequested && error == null) {
                    error = new IOException(getString(R.string.LocalTranscriptionDeleteError));
                }
            }
            downloads.remove(model.id, task);
            notifyListeners(model, error);
        }
    }

    private void finishInstallation(@NonNull Model model, @NonNull File partial, @NonNull DownloadTask task) throws Exception {
        synchronized (task) {
            if (task.cancelled) return;
            task.verifying = true;
        }
        notifyListeners(model, null);
        String actualSha256 = sha256(partial);
        if (!model.sha256.equalsIgnoreCase(actualSha256)) {
            if (!partial.delete()) {
                FileLog.e("Unable to delete model with invalid checksum: " + partial);
            }
            throw new IOException(getString(R.string.LocalTranscriptionModelChecksumMismatch));
        }

        synchronized (task) {
            if (task.cancelled) {
                return;
            }
            Model selectedBeforeInstall = getSelectedModel();
            boolean selectAfterInstall = selectedBeforeInstall.id.equals(model.id) || !isInstalled(selectedBeforeInstall);
            File destination = getModelFile(model);
            if (!partial.renameTo(destination)) {
                throw new IOException(getString(R.string.LocalTranscriptionModelLoadError));
            }
            verifiedModels.put(model.id, new VerifiedModel(destination.length(), destination.lastModified()));
            if (selectAfterInstall) {
                UnigramChatSettings.set("LocalTranscriptionModel", model.id);
            }
        }
    }

    private static boolean isExpectedContentRange(@Nullable String header, long expectedStart, long expectedTotal) {
        if (header == null) {
            return false;
        }
        java.util.regex.Matcher range = java.util.regex.Pattern
                .compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matcher(header);
        if (!range.matches()) return false;
        try {
            return Long.parseLong(range.group(1)) == expectedStart
                    && Long.parseLong(range.group(2)) == expectedTotal - 1
                    && Long.parseLong(range.group(3)) == expectedTotal;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    @NonNull
    private static String sha256(@NonNull File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[128 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) {
            result.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        return result.toString();
    }

    private void notifyListeners(@NonNull Model model, @Nullable Exception error) {
        AndroidUtilities.runOnUIThread(() -> {
            for (Listener listener : listeners) {
                listener.onModelStateChanged(model, error);
            }
        });
    }

    public interface Listener {
        void onModelStateChanged(@NonNull Model model, @Nullable Exception error);
    }

    public enum DownloadPhase { CONNECTING, DOWNLOADING, WAITING, VERIFYING, PAUSING, PAUSED }

    public static final class DownloadProgress {
        public final long downloadedBytes;
        public final long bytesPerSecond;
        public final long remainingSeconds;
        public final DownloadPhase phase;

        private DownloadProgress(long downloadedBytes, long bytesPerSecond, long remainingSeconds, DownloadPhase phase) {
            this.downloadedBytes = downloadedBytes;
            this.bytesPerSecond = bytesPerSecond;
            this.remainingSeconds = remainingSeconds;
            this.phase = phase;
        }
    }

    public static final class Model {
        public final String id;
        public final String displayName;
        public final int descriptionResId;
        public final String fileName;
        public final long sizeBytes;
        public final String sha256;
        public final String downloadUrl;
        public final boolean requires64Bit;
        public final boolean gguf;
        public final int maxSeconds64;
        public final int maxSeconds32;

        Model(String id, String displayName, int descriptionResId, String fileName, long sizeBytes, String sha256,
              boolean requires64Bit, boolean gguf, String downloadUrl, int maxSeconds64, int maxSeconds32) {
            this.id = id;
            this.displayName = displayName;
            this.descriptionResId = descriptionResId;
            this.fileName = fileName;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
            this.downloadUrl = downloadUrl + "?download=true";
            this.requires64Bit = requires64Bit;
            this.gguf = gguf;
            this.maxSeconds64 = maxSeconds64;
            this.maxSeconds32 = maxSeconds32;
        }
    }

    private static final class DownloadTask {
        volatile boolean cancelled;
        volatile boolean deleteRequested;
        volatile long downloadedBytes;
        volatile Call call;
        boolean verifying;
        long initialBytes;
        long startedAt;
        long lastDataAt;
    }

    private static final class VerifiedModel {
        final long sizeBytes;
        final long lastModified;

        private VerifiedModel(long sizeBytes, long lastModified) {
            this.sizeBytes = sizeBytes;
            this.lastModified = lastModified;
        }
    }
}
