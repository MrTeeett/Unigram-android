package org.telegram.ui.Components;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Host replay of the production setters; graphics and time are deterministic. */
public final class AnimatedTextQueueTest {
    private static int passed;
    private static int failed;

    private static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void text(CharSequence actual, String expected) {
        expect(TextUtils.equals(actual, expected), "expected " + expected + ", got " + actual);
    }

    private static void check(String name, Runnable test) {
        try {
            test.run();
            ++passed;
            System.out.println("PASS " + name);
        } catch (AssertionError failure) {
            ++failed;
            System.err.println("FAIL " + name + ": " + failure.getMessage());
        }
    }

    private static AnimatedTextView view() {
        AnimatedTextView view = new AnimatedTextView();
        view.setText("Connecting", false, true);
        view.setText("Unigram", true, true);
        expect(view.drawable.isAnimating(), "normal title animation must be running");
        return view;
    }

    private static AnimatedTextView.AnimatedTextDrawable drawable() {
        AnimatedTextView.AnimatedTextDrawable drawable = new AnimatedTextView.AnimatedTextDrawable();
        drawable.setText("Connecting", false, true);
        drawable.setText("Unigram", true, true);
        return drawable;
    }

    private static void finish(AnimatedTextView.AnimatedTextDrawable drawable) {
        for (int i = 0; drawable.isAnimating() && i < 10; ++i) drawable.animator.finish();
        expect(!drawable.isAnimating(), "animation queue must settle");
    }

    public static void main(String[] args) {
        check("view drops obsolete Updating after Connected", () -> {
            AnimatedTextView view = view();
            view.setText("Updating...", true, true);
            view.setText("Unigram", true, true);
            finish(view.drawable);
            text(view.drawable.getText(), "Unigram");
        });
        check("drawable drops obsolete Updating after Connected", () -> {
            AnimatedTextView.AnimatedTextDrawable drawable = drawable();
            drawable.setText("Updating...", true, true);
            drawable.setText("Unigram", true, true);
            finish(drawable);
            text(drawable.getText(), "Unigram");
        });
        check("latest distinct view title wins", () -> {
            AnimatedTextView view = view();
            view.setText("Updating...", true, true);
            view.setText("Waiting for network", true, true);
            finish(view.drawable);
            text(view.drawable.getText(), "Waiting for network");
        });
        check("latest distinct drawable title wins", () -> {
            AnimatedTextView.AnimatedTextDrawable drawable = drawable();
            drawable.setText("Updating...", true, true);
            drawable.setText("Waiting for network", true, true);
            finish(drawable);
            text(drawable.getText(), "Waiting for network");
        });
        check("immediate view title cancels pending animation", () -> {
            AnimatedTextView view = view();
            view.setText("Updating...", true, true);
            view.setText("Unigram", false, true);
            finish(view.drawable);
            text(view.drawable.getText(), "Unigram");
        });
        check("immediate drawable title cancels pending animation", () -> {
            AnimatedTextView.AnimatedTextDrawable drawable = drawable();
            drawable.setText("Updating...", true, true);
            drawable.setText("Unigram", false, true);
            finish(drawable);
            text(drawable.getText(), "Unigram");
        });
        check("cleared view title supersedes queued Updating", () -> {
            AnimatedTextView view = view();
            view.setText("Updating...", true, true);
            view.setText(null, true, true);
            finish(view.drawable);
            text(view.drawable.getText(), "");
        });
        check("cleared drawable title supersedes queued Updating", () -> {
            AnimatedTextView.AnimatedTextDrawable drawable = drawable();
            drawable.setText("Updating...", true, true);
            drawable.setText(null, true, true);
            finish(drawable);
            text(drawable.getText(), "");
        });
        check("queued view title retains upward animation", () -> {
            AnimatedTextView view = view();
            view.setText("Updating...", true, false);
            view.drawable.animator.finish();
            expect(view.drawable.isAnimating(), "queued upward change must still animate");
            expect(!view.drawable.moveDown, "queued change must preserve direction");
            finish(view.drawable);
        });
        check("reentrant layout update is not lost during replay", () -> {
            AnimatedTextView view = view();
            view.setText("Updating...", true, true);
            view.onRequestLayout = () -> view.setText("Latest", true, false);
            finish(view.drawable);
            text(view.drawable.getText(), "Latest");
        });
        check("interruptible animations preserve latest title", () -> {
            AnimatedTextView view = view();
            view.drawable.allowCancel = true;
            view.setText("Updating...", true, true);
            view.setText("Unigram", true, false);
            finish(view.drawable);
            text(view.drawable.getText(), "Unigram");
        });
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static final class TextUtils {
        static boolean equals(CharSequence first, CharSequence second) {
            return Objects.equals(first == null ? null : first.toString(), second == null ? null : second.toString());
        }
    }

    private static class Animator { }

    private static class AnimatorListenerAdapter {
        public void onAnimationEnd(Animator animation) { }
    }

    private static final class ValueAnimator extends Animator {
        interface UpdateListener { void update(ValueAnimator animator); }
        final List<AnimatorListenerAdapter> listeners = new ArrayList<>();
        boolean running;
        static ValueAnimator ofFloat(float from, float to) { return new ValueAnimator(); }
        void addUpdateListener(UpdateListener listener) { }
        void addListener(AnimatorListenerAdapter listener) { listeners.add(listener); }
        void setStartDelay(long delay) { }
        void setDuration(long duration) { }
        void setInterpolator(Object interpolator) { }
        Object getAnimatedValue() { return 1f; }
        void start() { running = true; }
        boolean isRunning() { return running; }
        void cancel() { if (running) finish(); }
        void finish() {
            running = false;
            for (AnimatorListenerAdapter listener : new ArrayList<>(listeners)) listener.onAnimationEnd(this);
        }
    }

    private static final class Rect {
        int width() { return 320; }
    }

    private static final class StaticLayout {
        final int width;
        StaticLayout(CharSequence text) { width = text.length(); }
        int getHeight() { return 1; }
    }

    private static final class AndroidUtilities {
        static boolean isRTL(CharSequence text) { return false; }
    }

    private static final class WordSequence implements CharSequence {
        final CharSequence value;
        WordSequence(CharSequence value) { this.value = value; }
        public int length() { return value.length(); }
        public char charAt(int index) { return value.charAt(index); }
        public CharSequence subSequence(int start, int end) { return value.subSequence(start, end); }
    }

    private static final class AnimatedTextView {
        final AnimatedTextDrawable drawable = new AnimatedTextDrawable();
        private CharSequence toSetText;
        private boolean toSetMoveDown;
        private boolean first = true;
        private int lastMaxWidth = 320;
        Runnable onRequestLayout;

        AnimatedTextView() {
            drawable.setOnAnimationFinishListener(() -> /* VIEW_FINISH */);
        }

        int getPaddingLeft() { return 0; }
        int getPaddingRight() { return 0; }
        int getPaddingTop() { return 0; }
        int getPaddingBottom() { return 0; }
        int getMeasuredHeight() { return 1; }
        void requestLayout() {
            Runnable callback = onRequestLayout;
            onRequestLayout = null;
            if (callback != null) callback.run();
        }

        /* VIEW_SETTER */

        private static final class AnimatedTextDrawable {
            interface RegionCallback { void run(CharSequence part, int from, int to); }
            private static final class Part {
                final StaticLayout layout;
                final float width;
                final float baseline = 1, belowBaseline = 0;
                Part(StaticLayout layout, float offset, int opposite) { this.layout = layout; width = layout.width; }
            }
            private CharSequence currentText, oldText, toSetText;
            private boolean toSetTextMoveDown, allowCancel, splitByWords, isRTL, moveDown;
            private float currentWidth, currentHeight, oldWidth, oldHeight, t, rawT;
            private float currentBaseline, oldBaseline, currentBelowBaseline, oldBelowBaseline;
            private static final Object LINEAR_INTERPOLATOR = new Object();

            private float interpolate(float progress) { return progress; }
            /* HEIGHT_HELPERS */
            private int overrideFullWidth;
            private final Rect bounds = new Rect();
            private Part[] currentParts, oldParts;
            private ValueAnimator animator;
            private Runnable widthUpdatedListener, onAnimationFinishListener;
            private long animateDelay = 0, animateDuration = 320;
            private Object animateInterpolator;

            void setOnAnimationFinishListener(Runnable listener) { onAnimationFinishListener = listener; }
            boolean isAnimating() { return animator != null && animator.isRunning(); }
            CharSequence getText() { return currentText; }
            float getWidth() { return currentWidth; }
            void setBounds(int left, int top, int right, int bottom) { }
            StaticLayout makeLayout(CharSequence text, int width) { return new StaticLayout(text); }
            void clearCurrentParts() { currentParts = null; }
            void clearOldParts() { oldParts = null; }
            void invalidateSelf() { }
            void diff(CharSequence from, CharSequence to, RegionCallback equal, RegionCallback added, RegionCallback removed) {
                added.run(to, 0, to.length());
                removed.run(from, 0, from.length());
            }

            /* DRAWABLE_SETTER */
        }
    }
}
