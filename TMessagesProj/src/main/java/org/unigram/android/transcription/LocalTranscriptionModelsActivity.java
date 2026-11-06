package org.unigram.android.transcription;

import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.unigram.android.settings.UnigramGeneralSettingsCell;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;
import java.util.Locale;

import static org.telegram.messenger.LocaleController.getString;

public final class LocalTranscriptionModelsActivity extends UniversalFragment implements WhisperModelManager.Listener {
    private static final int OTHER_MODELS = -1;
    private final WhisperModelManager manager = WhisperModelManager.getInstance();
    private final boolean otherModels;
    private boolean resumed;
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            for (WhisperModelManager.Model model : WhisperModelManager.MODELS) {
                if (manager.isDownloading(model)) {
                    refreshProgress();
                    break;
                }
            }
            AndroidUtilities.runOnUIThread(this, 1000);
        }
    };

    public LocalTranscriptionModelsActivity() {
        this(false);
    }

    private LocalTranscriptionModelsActivity(boolean otherModels) {
        this.otherModels = otherModels;
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = true;
        refreshProgress();
        AndroidUtilities.cancelRunOnUIThread(progressTick);
        AndroidUtilities.runOnUIThread(progressTick, 1000);
    }

    @Override
    public void onPause() {
        resumed = false;
        AndroidUtilities.cancelRunOnUIThread(progressTick);
        super.onPause();
    }

    @Override
    public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        manager.addListener(this);
        return true;
    }

    @Override
    public void onFragmentDestroy() {
        resumed = false;
        AndroidUtilities.cancelRunOnUIThread(progressTick);
        manager.removeListener(this);
        super.onFragmentDestroy();
    }

    @Override
    protected CharSequence getTitle() {
        return getString(otherModels ? R.string.LocalTranscriptionOtherModels : R.string.LocalTranscriptionModels);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (!otherModels) {
            items.add(UItem.asShadow(getString(manager.getRecommendedModel().requires64Bit
                    ? R.string.LocalTranscriptionRecommendedInfo64 : R.string.LocalTranscriptionRecommendedInfo32)));
        }
        items.add(UItem.asHeader(getString(R.string.LocalTranscriptionAvailableModels)));
        for (WhisperModelManager.Model model : otherModels ? manager.getOtherModels() : manager.getModelChoices()) {
            int i = WhisperModelManager.MODELS.indexOf(model);
            WhisperModelManager.DownloadProgress progress = manager.getDownloadProgress(model);
            String status;
            if (!manager.isSupportedOnDevice(model)) status = getString(R.string.LocalTranscriptionModelRequires64Bit);
            else if (progress != null) status = progressStatus(progress);
            else if (manager.isInstalled(model)) status = getString(manager.getSelectedModel() == model
                    ? R.string.LocalTranscriptionInstalledSelected : R.string.LocalTranscriptionInstalledTapToSelect);
            else status = getString(manager.hasPartialDownload(model)
                    ? R.string.LocalTranscriptionPaused : R.string.LocalTranscriptionTapToDownload);
            items.add(UnigramGeneralSettingsCell.Factory.of(i + 1, manager.getModelName(model),
                    getString(model.descriptionResId) + "\n" + AndroidUtilities.formatFileSize(model.sizeBytes)
                            + "\n" + status, null, false, false, true));
            if (progress != null) {
                items.add(ModelDownloadProgressCell.Factory.of(100 + i, progressDetails(model, progress),
                        progress.downloadedBytes / (float) model.sizeBytes,
                        progress.phase == WhisperModelManager.DownloadPhase.VERIFYING));
            }
        }
        if (!otherModels && !manager.getOtherModels().isEmpty()) {
            items.add(UnigramGeneralSettingsCell.Factory.of(OTHER_MODELS, getString(R.string.LocalTranscriptionOtherModels),
                    getString(R.string.LocalTranscriptionOtherModelsInfo), null, false, false, true));
        }
        items.add(UItem.asShadow(getString(otherModels
                ? R.string.LocalTranscriptionOtherModelsInfo : R.string.LocalTranscriptionModelsInfo)));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == OTHER_MODELS) {
            presentFragment(new LocalTranscriptionModelsActivity(true));
            return;
        }
        if (getParentActivity() == null || item.id < 1 || item.id > WhisperModelManager.MODELS.size()) return;
        WhisperModelManager.Model model = WhisperModelManager.MODELS.get(item.id - 1);
        if (manager.isDownloading(model)) {
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(manager.getModelName(model)).setMessage(getString(R.string.LocalTranscriptionPauseDownloadConfirm))
                    .setPositiveButton(getString(R.string.LocalTranscriptionPauseAction), (dialog, which) -> manager.pauseDownload(model))
                    .setNegativeButton(getString(R.string.Cancel), null).create());
        } else if (manager.isInstalled(model) || manager.hasPartialDownload(model)) {
            CharSequence[] actions = {getString(manager.isInstalled(model)
                    ? R.string.LocalTranscriptionUseModel : R.string.LocalTranscriptionResumeAction), getString(R.string.Delete)};
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(manager.getModelName(model)).setItems(actions, (dialog, which) -> {
                        if (which == 1) confirmDelete(model);
                        else if (manager.isInstalled(model)) manager.selectModel(model);
                        else confirmDownload(model);
                    }).create());
        } else {
            confirmDownload(model);
        }
    }

    private void confirmDownload(WhisperModelManager.Model model) {
        if (!manager.isSupportedOnDevice(model)) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error,
                    getString(R.string.LocalTranscriptionModelRequires64Bit)).show();
            return;
        }
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(manager.getModelName(model))
                .setMessage(getString(model.descriptionResId) + "\n\n" + AndroidUtilities.formatFileSize(model.sizeBytes)
                        + "\n" + getString(R.string.LocalTranscriptionDownloadSource))
                .setPositiveButton(getString(manager.hasPartialDownload(model)
                        ? R.string.LocalTranscriptionResumeAction : R.string.LocalTranscriptionDownloadAction),
                        (dialog, which) -> manager.download(model))
                .setNegativeButton(getString(R.string.Cancel), null).create());
    }

    private void confirmDelete(WhisperModelManager.Model model) {
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(manager.getModelName(model)).setMessage(getString(R.string.LocalTranscriptionDeleteModelConfirm))
                .setPositiveButton(getString(R.string.Delete), (dialog, which) -> manager.delete(model))
                .setNegativeButton(getString(R.string.Cancel), null).create());
    }

    @Override
    public void onModelStateChanged(@NonNull WhisperModelManager.Model model, @Nullable Exception error) {
        refreshProgress();
        if (error != null && getParentActivity() != null) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, error.getLocalizedMessage()).show();
        }
    }

    private void refreshProgress() {
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    private static String progressStatus(WhisperModelManager.DownloadProgress progress) {
        switch (progress.phase) {
            case CONNECTING: return getString(R.string.LocalTranscriptionConnecting);
            case WAITING: return getString(R.string.LocalTranscriptionWaitingForData);
            case VERIFYING: return getString(R.string.LocalTranscriptionVerifying);
            case PAUSING: return getString(R.string.LocalTranscriptionPausing);
            case PAUSED: return getString(R.string.LocalTranscriptionPaused);
            default: return getString(R.string.LocalTranscriptionDownloading);
        }
    }

    private static String progressDetails(WhisperModelManager.Model model, WhisperModelManager.DownloadProgress progress) {
        String text = getString(R.string.LocalTranscriptionDownloaded) + ": "
                + AndroidUtilities.formatFileSize(progress.downloadedBytes) + " / "
                + AndroidUtilities.formatFileSize(model.sizeBytes) + " · "
                + progress.downloadedBytes * 100 / model.sizeBytes + "%";
        if (progress.phase == WhisperModelManager.DownloadPhase.DOWNLOADING) {
            if (progress.remainingSeconds < 0) return text + "\n" + getString(R.string.LocalTranscriptionEstimating);
            long seconds = progress.remainingSeconds;
            String duration = String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
            text += "\n" + getString(R.string.LocalTranscriptionDownloadSpeed) + ": "
                    + AndroidUtilities.formatFileSize(progress.bytesPerSecond) + getString(R.string.LocalTranscriptionPerSecond)
                    + "\n" + getString(R.string.LocalTranscriptionTimeRemaining) + ": " + duration;
        }
        return text;
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
