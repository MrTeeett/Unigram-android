package org.unigram.android.transcription;

import android.text.TextUtils;
import android.widget.Toast;

import org.unigram.android.settings.UnigramChatSettings;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLoadOperation;
import org.telegram.messenger.FilePathDatabase;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.TranscribeButton;

import java.io.File;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.telegram.messenger.LocaleController.getString;

public final class UnigramLocalTranscription {
    private static final long MAX_AUDIO_BYTES = 128L * 1024 * 1024;
    private static Job active;

    private static final class Job implements NotificationCenter.NotificationCenterDelegate {
        final MessageObject message;
        final long userId;
        final AtomicBoolean cancelled = new AtomicBoolean();
        String downloadingFile;
        FileLoadOperation download;
        File downloadDirectory;

        Job(MessageObject message) {
            this.message = message;
            userId = UserConfig.getInstance(message.currentAccount).getClientUserId();
        }

        boolean matches(MessageObject other) {
            return other != null && other.currentAccount == message.currentAccount
                    && other.getDialogId() == message.getDialogId() && other.getId() == message.getId();
        }

        @Override
        public void didReceivedNotification(int id, int account, Object... args) {
            if (account != message.currentAccount || active != this) return;
            if (id == NotificationCenter.appDidLogout) {
                cancel(this);
            } else if (downloadingFile != null && args.length > 0 && downloadingFile.equals(args[0])) {
                if (id == NotificationCenter.fileLoaded) {
                    File file = args.length > 1 && args[1] instanceof File ? (File) args[1] : localFile(message);
                    startTranscription(this, file);
                } else if (id == NotificationCenter.fileLoadFailed) {
                    complete(this, null, new IllegalStateException(getString(R.string.LocalTranscriptionAudioDownloadError)));
                }
            }
        }

        void stopWaitingForDownload() {
            downloadingFile = null;
            NotificationCenter center = NotificationCenter.getInstance(message.currentAccount);
            center.removeObserver(this, NotificationCenter.fileLoaded);
            center.removeObserver(this, NotificationCenter.fileLoadFailed);
        }
    }

    private UnigramLocalTranscription() {}

    public static boolean selected() {
        return UnigramChatSettings.integer("TranscribeProvider") == 5;
    }

    public static boolean tinyAsrSelected() {
        return UnigramChatSettings.integer("TranscribeProvider") == 6;
    }

    public static boolean offlineSelected() {
        int provider = UnigramChatSettings.integer("TranscribeProvider");
        return provider == 5 || provider == 6;
    }

    public static boolean available(MessageObject message) {
        return selected() && eligible(message);
    }

    public static boolean eligible(MessageObject message) {
        return message != null && message.messageOwner != null && message.isSent() && !message.scheduled
                && (message.isVoice() || message.isRoundVideo()) && !message.isQuickReply()
                && !message.isRepostPreview && !message.isSecretMedia()
                && (message.messageOwner.media == null || message.messageOwner.media.ttl_seconds == 0);
    }

    public static boolean isRunning(MessageObject message) {
        return active != null && active.matches(message) && !active.cancelled.get();
    }

    public static boolean handles(MessageObject message) {
        return selected() || isRunning(message);
    }

    public static void toggle(MessageObject message) {
        if (isRunning(message)) {
            cancel(active);
            message.messageOwner.voiceTranscriptionOpen = false;
            notifyChanged(message);
            return;
        }
        if (!available(message)) return;
        if (message.messageOwner.voiceTranscriptionFinal && !TextUtils.isEmpty(message.messageOwner.voiceTranscription)) {
            message.messageOwner.voiceTranscriptionOpen = !message.messageOwner.voiceTranscriptionOpen;
            if (message.messageOwner.voiceTranscriptionOpen) TranscribeButton.openVideoTranscription(message);
            MessagesStorage.getInstance(message.currentAccount).updateMessageVoiceTranscriptionOpen(
                    message.getDialogId(), message.getId(), message.messageOwner);
            notifyChanged(message);
            return;
        }
        if (active != null) {
            reject(message, R.string.LocalTranscriptionBusy);
            return;
        }
        WhisperModelManager models = WhisperModelManager.getInstance();
        WhisperModelManager.Model model = models.getSelectedModel();
        if (!models.isSupportedOnDevice(model)) {
            reject(message, R.string.LocalTranscriptionModelRequires64Bit);
            return;
        }
        if (!models.isInstalled(model)) {
            reject(message, R.string.LocalTranscriptionModelNotInstalled);
            return;
        }
        TLRPC.Document document = message.getDocument();
        if (document == null) {
            reject(message, R.string.LocalTranscriptionAudioDecodeError);
            return;
        }
        if (document.size > MAX_AUDIO_BYTES) {
            reject(message, R.string.LocalTranscriptionAudioTooLong);
            return;
        }
        Job job = new Job(message);
        active = job;
        NotificationCenter center = NotificationCenter.getInstance(message.currentAccount);
        center.addObserver(job, NotificationCenter.appDidLogout);
        notifyChanged(message);
        File file = localFile(message);
        if (file != null) {
            startTranscription(job, file);
            return;
        }
        job.downloadDirectory = new File(new File(FileLoader.getInternalCacheDir(), "unigram-transcription"), UUID.randomUUID().toString());
        if (!job.downloadDirectory.mkdirs()) {
            complete(job, null, new IllegalStateException(getString(R.string.LocalTranscriptionAudioDownloadError)));
            return;
        }
        job.download = new FileLoadOperation(document, message);
        job.download.setEncryptFile(true);
        job.download.setPaths(message.currentAccount, FileLoader.getAttachFileName(document), null,
                job.downloadDirectory, job.downloadDirectory, null);
        job.download.setDelegate(new FileLoadOperation.FileLoadOperationDelegate() {
            @Override public void didPreFinishLoading(FileLoadOperation operation, File file) { }
            @Override public void didFinishLoadingFile(FileLoadOperation operation, File file) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (active != job || job.cancelled.get()) cleanupDownload(job);
                    else startTranscription(job, file);
                });
            }
            @Override public void didFailedLoadingFile(FileLoadOperation operation, int state) {
                AndroidUtilities.runOnUIThread(() -> complete(job, null,
                        new IllegalStateException(getString(R.string.LocalTranscriptionAudioDownloadError))));
            }
            @Override public void didChangedLoadProgress(FileLoadOperation operation, long loaded, long total) { }
            @Override public void saveFilePath(FilePathDatabase.PathData data, File file) { }
            @Override public boolean hasAnotherRefOnFile(String path) { return false; }
            @Override public boolean isLocallyCreatedFile(String path) { return false; }
        });
        org.telegram.messenger.Utilities.stageQueue.postRunnable(() -> {
            if (!job.cancelled.get()) job.download.start();
        });
    }

    private static File localFile(MessageObject message) {
        File file = TextUtils.isEmpty(message.messageOwner.attachPath) ? null : new File(message.messageOwner.attachPath);
        if (file != null && file.isFile()) return file;
        FileLoader loader = FileLoader.getInstance(message.currentAccount);
        file = loader.getPathToMessage(message.messageOwner);
        if (file.isFile()) return file;
        file = loader.getPathToMessage(message.messageOwner, true, true);
        return file.isFile() ? file : null;
    }

    private static void startTranscription(Job job, File file) {
        if (active != job || job.cancelled.get()) return;
        job.stopWaitingForDownload();
        if (file == null || !file.isFile()) {
            complete(job, null, new IllegalStateException(getString(R.string.LocalTranscriptionAudioDownloadError)));
            return;
        }
        if (file.length() > MAX_AUDIO_BYTES) {
            complete(job, null, new IllegalStateException(getString(R.string.LocalTranscriptionAudioTooLong)));
            return;
        }
        if (job.downloadDirectory == null) job.message.mediaExists = true;
        LocalWhisperTranscriber.transcribe(file.getAbsolutePath(), job.cancelled, (text, error) ->
                AndroidUtilities.runOnUIThread(() -> complete(job, text, error)));
    }

    private static void cancel(Job job) {
        job.cancelled.set(true);
        LocalWhisperTranscriber.unload();
        job.stopWaitingForDownload();
        NotificationCenter.getInstance(job.message.currentAccount).removeObserver(job, NotificationCenter.appDidLogout);
        if (active == job) active = null;
        if (job.download != null) job.download.cancel();
        cleanupDownload(job);
    }

    private static void cleanupDownload(Job job) {
        if (job.downloadDirectory == null) return;
        File[] files = job.downloadDirectory.listFiles();
        if (files != null) for (File file : files) file.delete();
        job.downloadDirectory.delete();
    }

    private static void complete(Job job, String text, Exception error) {
        cleanupDownload(job);
        job.stopWaitingForDownload();
        NotificationCenter.getInstance(job.message.currentAccount).removeObserver(job, NotificationCenter.appDidLogout);
        if (active != job) return;
        active = null;
        MessageObject message = job.message;
        UserConfig user = UserConfig.getInstance(message.currentAccount);
        if (!user.isClientActivated() || user.getClientUserId() != job.userId) return;
        if (!job.cancelled.get()) {
            if (error == null) {
                message.messageOwner.voiceTranscriptionId = 0;
                message.messageOwner.voiceTranscription = text;
                message.messageOwner.voiceTranscriptionWords = null;
                message.messageOwner.voiceTranscriptionLocal = true;
                message.messageOwner.voiceTranscriptionFinal = true;
                message.messageOwner.voiceTranscriptionOpen = true;
                TranscribeButton.openVideoTranscription(message);
                MessagesStorage.getInstance(message.currentAccount).updateMessageVoiceTranscription(
                        message.getDialogId(), message.getId(), text, message.messageOwner);
            } else {
                message.messageOwner.voiceTranscriptionOpen = false;
                message.messageOwner.voiceTranscriptionFinal = false;
                showError(error.getLocalizedMessage() == null
                        ? getString(R.string.LocalTranscriptionNativeError) : error.getLocalizedMessage());
            }
        }
        notifyChanged(message);
    }

    private static void reject(MessageObject message, int error) {
        message.messageOwner.voiceTranscriptionOpen = false;
        message.messageOwner.voiceTranscriptionFinal = false;
        notifyChanged(message);
        showError(getString(error));
    }

    private static void notifyChanged(MessageObject message) {
        NotificationCenter.getInstance(message.currentAccount).postNotificationName(NotificationCenter.voiceTranscriptionUpdate,
                message, null, null,
                message.messageOwner.voiceTranscriptionOpen, message.messageOwner.voiceTranscriptionFinal);
    }

    private static void showError(String error) {
        Toast.makeText(ApplicationLoader.applicationContext, error, Toast.LENGTH_LONG).show();
    }
}
