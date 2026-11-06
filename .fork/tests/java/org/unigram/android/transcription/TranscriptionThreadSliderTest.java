package org.unigram.android.transcription;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

public final class TranscriptionThreadSliderTest {
    static int stored, writes;
    static boolean russian;
    static AlertDialog.Builder shown;

    static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    static void show(int initial) {
        stored = initial;
        writes = 0;
        String key = "LocalTranscriptionThreads";
        String title = "CPU threads";
        // PRODUCTION_THREAD_SLIDER
    }

    static Object getParentActivity() { return null; }
    static Object getResourceProvider() { return null; }
    static void showDialog(AlertDialog.Builder dialog) { shown = dialog; }
    static void save(String key, int value) { stored = value; writes++; }

    static final class UnigramChatSettings {
        static int integer(String key) { return stored; }
        static boolean russian() { return russian; }
    }
    static final class R {
        static final class string { static final int Save = 1, Cancel = 2; }
    }
    static final class LocaleController {
        static String getString(int resource) { return Integer.toString(resource); }
    }
    static final class SlideIntChooseView {
        int value;
        Options options;
        IntConsumer changed;
        CharSequence description;
        SlideIntChooseView(Object context, Object resources) {}
        void setContentDescription(CharSequence text) { description = text; }
        void set(int value, Options options, IntConsumer changed) {
            this.value = value; this.options = options; this.changed = changed;
        }
        void drag(int value) {
            check(value >= options.min && value <= options.max, "test drag is inside the widget range");
            changed.accept(value);
        }
        static final class Options {
            int min, max;
            IntFunction<CharSequence> text;
            static Options make(int style, int min, int max, IntFunction<CharSequence> text) {
                Options result = new Options();
                result.min = min; result.max = max; result.text = text;
                return result;
            }
        }
    }
    interface Click { void run(Object dialog, int which); }
    static final class AlertDialog {
        static final class Builder {
            SlideIntChooseView view;
            Click positive, negative;
            Builder(Object context, Object resources) {}
            Builder setTitle(CharSequence text) { return this; }
            Builder setView(SlideIntChooseView view) { this.view = view; return this; }
            Builder setPositiveButton(CharSequence text, Click action) { positive = action; return this; }
            Builder setNegativeButton(CharSequence text, Click action) { negative = action; return this; }
            Builder create() { return this; }
        }
    }

    public static void main(String[] args) {
        int cpus = Integer.parseInt(args[0]);
        check(Runtime.getRuntime().availableProcessors() == cpus, "controlled CPU count is effective");
        show(16);
        check(shown.view.value == cpus, "stored thread count is clamped to available CPUs");
        check(shown.view.options.min == 0 && shown.view.options.max == cpus, "slider includes Auto and available CPUs");
        check("CPU threads".contentEquals(shown.view.description), "slider has an accessible name");
        check("Auto".contentEquals(shown.view.options.text.apply(0)), "zero is labelled Auto");
        shown.view.drag(0);
        check(writes == 0 && stored == 16, "dragging does not write preferences");
        shown.positive.run(null, 0);
        check(writes == 1 && stored == 0, "Save writes the selected value once");
        russian = true;
        show(0);
        check("Авто".contentEquals(shown.view.options.text.apply(0)), "Auto is localized");
        shown.view.drag(cpus);
        if (shown.negative != null) shown.negative.run(null, 0);
        check(writes == 0 && stored == 0, "Cancel leaves preferences intact");
        show(0);
        shown.view.drag(cpus);
        shown.positive.run(null, 0);
        check(writes == 1 && stored == cpus, "numeric choice is saved after confirmation");
        System.out.println("Production transcription slider passed for " + cpus + " CPU(s)");
    }
}
