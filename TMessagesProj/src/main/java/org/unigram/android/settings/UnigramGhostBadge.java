package org.unigram.android.settings;

import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.view.View;
import org.unigram.shared.contracts.UnigramGhostMode;
import org.unigram.shared.contracts.UnigramSettingsFile;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import java.io.IOException;

/** One drawable per header surface, with the same account state and colors. */
public final class UnigramGhostBadge {
    private Drawable drawable;

    public boolean show(BaseFragment fragment, int account,
                        AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable status,
                        boolean animated, View clickTarget) {
        UnigramGhostMode.Config config = UnigramGhostSettings.get(account);
        if (config.mask == 0 || fragment == null || fragment.getContext() == null) {
            if (clickTarget != null) {
                clickTarget.setOnClickListener(null);
                clickTarget.setClickable(false);
                clickTarget.setContentDescription(null);
            }
            return false;
        }
        if (drawable == null) {
            drawable = new AnimatedEmojiDrawable.WrapSizeDrawable(
                    fragment.getContext().getResources().getDrawable(R.drawable.unigram_ghost).mutate(),
                    AndroidUtilities.dp(20), AndroidUtilities.dp(20));
        }
        int color = fragment.getThemedColor(config.active() ? Theme.key_profile_verifiedBackground : Theme.key_actionBarDefaultIcon);
        if (!config.active()) color = Theme.multAlpha(color, 0.6f);
        drawable.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        status.set(drawable, animated);
        status.setParticles(false, animated);
        status.setColor(color);
        status.invalidate();
        if (clickTarget != null) {
            UnigramSettingsFile.Account expected = identity(account);
            clickTarget.setOnClickListener(view -> {
                UnigramSettingsFile.Account current = identity(account);
                if (expected != null && current != null && expected.matches(current)
                        && fragment.getCurrentAccount() == account) {
                    fragment.presentFragment(new UnigramGhostSettingsActivity(account, null));
                }
            });
            clickTarget.setContentDescription(UnigramGhostSettings.title() + ": " + UnigramGhostSettings.status(config));
            clickTarget.invalidate();
        }
        return true;
    }

    private static UnigramSettingsFile.Account identity(int account) {
        if (!UserConfig.getInstance(account).isClientActivated()) return null;
        try { return UnigramSettingsTransfer.account(account); }
        catch (IOException unavailable) { return null; }
    }
}
