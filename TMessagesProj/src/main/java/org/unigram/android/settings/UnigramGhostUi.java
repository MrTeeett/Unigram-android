package org.unigram.android.settings;

import org.unigram.shared.contracts.UnigramGhostMode;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.DialogsActivity;
import java.io.IOException;

/** Native dialogs header and quick menu; observers belong to DialogsActivity. */
public final class UnigramGhostUi {
    private final DialogsActivity fragment;
    private final UnigramGhostBadge badge = new UnigramGhostBadge();

    public UnigramGhostUi(DialogsActivity fragment) { this.fragment = fragment; }

    public boolean showStatus(AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable status, boolean animated) {
        if (!badge.show(fragment, fragment.getCurrentAccount(), status, animated, null)) return false;
        UnigramSettingsFile.Account account = account();
        fragment.getActionBar().setRightDrawableOnClick(view -> open(account));
        return true;
    }

    public void addMenu(ItemOptions menu) {
        UnigramSettingsFile.Account account = account();
        if (account == null) return;
        UnigramGhostMode.Config config = UnigramGhostSettings.get(fragment.getCurrentAccount());
        boolean enabled = !config.active();
        menu.addChecked(config.active(), R.drawable.unigram_ghost,
                UnigramGhostSettings.label(enabled ? "Включить режим призрака" : "Выключить режим призрака",
                        enabled ? "Enable ghost mode" : "Disable ghost mode"),
                () -> setEnabled(account, enabled), () -> open(account));
    }

    private UnigramSettingsFile.Account account() {
        if (!UserConfig.getInstance(fragment.getCurrentAccount()).isClientActivated()) return null;
        try { return UnigramSettingsTransfer.account(fragment.getCurrentAccount()); }
        catch (IOException unavailable) { return null; }
    }
    private boolean current(UnigramSettingsFile.Account expected) {
        UnigramSettingsFile.Account current = account();
        return expected != null && current != null && expected.matches(current);
    }
    private void open(UnigramSettingsFile.Account expected) {
        if (current(expected)) fragment.presentFragment(new UnigramGhostSettingsActivity(fragment.getCurrentAccount(), null));
    }
    private void setEnabled(UnigramSettingsFile.Account expected, boolean enabled) {
        int slot = fragment.getCurrentAccount();
        if (!current(expected)) return;
        UnigramGhostMode.Config next = UnigramGhostSettings.get(slot).toggle(enabled);
        boolean success = UnigramGhostSettings.set(slot, next);
        if (fragment.getParentActivity() != null) BulletinFactory.of(fragment).createSimpleBulletin(
                success ? R.raw.contact_check : R.raw.error,
                success ? UnigramGhostSettings.title() + ": " + UnigramGhostSettings.status(next)
                        : UnigramGhostSettings.label("Не удалось сохранить режим призрака", "Could not save ghost mode")).show();
    }
}
