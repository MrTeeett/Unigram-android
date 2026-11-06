package org.unigram.android.settings;

import android.content.Context;

import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.Components.SizeNotifierFrameLayout;

public final class UnigramHaptic {
    private UnigramHaptic() {
    }

    public static boolean enabled() {
        return !UnigramChatSettings.bool("DisableVibration");
    }

    public abstract static class CellLayout extends android.view.ViewGroup {
        public CellLayout(Context context) {
            super(context);
        }

        @Override
        public boolean performHapticFeedback(int feedbackConstant, int flags) {
            return enabled() && super.performHapticFeedback(feedbackConstant, flags);
        }
    }

    public static class FrameLayout extends android.widget.FrameLayout {
        public FrameLayout(Context context) {
            super(context);
        }

        @Override
        public boolean performHapticFeedback(int feedbackConstant, int flags) {
            return enabled() && super.performHapticFeedback(feedbackConstant, flags);
        }
    }

    public static class ChatLayout extends SizeNotifierFrameLayout {
        public ChatLayout(Context context, INavigationLayout parentLayout) {
            super(context, parentLayout);
        }

        @Override
        public boolean performHapticFeedback(int feedbackConstant, int flags) {
            return enabled() && super.performHapticFeedback(feedbackConstant, flags);
        }
    }

    public static class RecyclerView extends androidx.recyclerview.widget.RecyclerView {
        public RecyclerView(Context context) {
            super(context);
        }

        @Override
        public boolean performHapticFeedback(int feedbackConstant, int flags) {
            return enabled() && super.performHapticFeedback(feedbackConstant, flags);
        }
    }
}
