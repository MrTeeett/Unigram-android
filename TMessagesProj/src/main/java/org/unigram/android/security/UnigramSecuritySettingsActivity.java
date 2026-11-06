package org.unigram.android.security;

import android.view.View;

import org.unigram.android.settings.UnigramGeneralSettingsCell;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.unigram.android.settings.UnigramSettingsFragment;

import java.util.ArrayList;

public final class UnigramSecuritySettingsActivity extends UnigramSettingsFragment {
    @Override protected CharSequence getTitle() {
        return UnigramEncryptionMode.label("Безопасность", "Security");
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UnigramGeneralSettingsCell.Factory.check(1, UnigramEncryptionMode.label("Шифрование данных", "Data encryption"))
                .setChecked(UnigramEncryptionMode.isEnabled()));
        items.add(UItem.asShadow(UnigramEncryptionMode.label(
                "Защищает локальную переписку, ключи входа, настройки, темы и фон ключом этого устройства. Изменение применяется ко всем аккаунтам. Для переноса данных нужно закрыть и снова открыть Unigram.",
                "Protects local messages, login keys, settings, themes and wallpapers with this device's key. The choice applies to all accounts. Close and reopen Unigram to convert the saved data.")));
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id != 1 || getParentActivity() == null) return;
        final boolean enabled = UnigramEncryptionMode.isEnabled();
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(enabled ? UnigramEncryptionMode.label("Отключить шифрование?", "Disable encryption?")
                        : UnigramEncryptionMode.label("Включить шифрование?", "Enable encryption?"))
                .setMessage(enabled ? UnigramEncryptionMode.label(
                        "Сохранённые данные будут перенесены в незашифрованный вид. После закрытия снова откройте Unigram и дождитесь завершения переноса.",
                        "Saved data will be converted to an unencrypted format. Reopen Unigram after it closes and wait for the conversion to finish.")
                        : UnigramEncryptionMode.label("После закрытия снова откройте Unigram. Данные будут зашифрованы ключом этого устройства.",
                        "Reopen Unigram after it closes. Saved data will be encrypted with this device's key."))
                .setPositiveButton(UnigramEncryptionMode.label("Применить и закрыть Unigram", "Apply and close Unigram"), (dialog, which) -> {
                    try {
                        UnigramEncryptionMode.requestChange(getParentActivity().getApplicationContext(), !enabled);
                        getParentActivity().finishAndRemoveTask();
                        android.os.Process.killProcess(android.os.Process.myPid());
                    } catch (Exception e) {
                        UnigramDeviceProfile.logFailure("encryption-mode-change", e);
                        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                                .setTitle(UnigramEncryptionMode.label("Режим не изменён", "Mode was not changed"))
                                .setMessage(UnigramEncryptionMode.label(
                                        "Не удалось подготовить перенос данных. Исходные файлы сохранены; шифрование остаётся в прежнем режиме.",
                                        "Could not prepare the data conversion. Original files were preserved; encryption remains in its previous mode."))
                                .setPositiveButton(LocaleController.getString(R.string.OK), null).create());
                    }
                }).setNegativeButton(LocaleController.getString(R.string.Cancel), null).create());
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
