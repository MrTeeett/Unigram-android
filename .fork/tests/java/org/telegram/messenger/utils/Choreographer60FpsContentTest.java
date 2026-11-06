package org.telegram.messenger.utils;

import android.graphics.drawable.Drawable;
import android.view.Choreographer;
import android.view.View;

public final class Choreographer60FpsContentTest {
    private static final Choreographer CLOCK = Choreographer.getInstance();
    private static final Choreographer60FpsContent SCHEDULER = Choreographer60FpsContent.getInstance();

    private static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void tick() {
        expect(CLOCK.pendingFrames() == 1, "Exactly one root callback may be scheduled");
        CLOCK.tick();
        expect(CLOCK.pendingFrames() <= 1, "Reentrant work must share the root callback");
    }

    private static void idle() {
        expect(CLOCK.pendingFrames() == 0, "No VSYNC subscription may remain without work");
    }

    private static void oneShotAndRestart() {
        int[] calls = {0};
        Choreographer60FpsContent.FrameCallback callback = time -> ++calls[0];
        SCHEDULER.post(callback);
        SCHEDULER.post(callback);
        tick();
        expect(calls[0] == 1, "One-shot duplicates must coalesce and run on the next frame");
        idle();
        SCHEDULER.post(callback);
        tick();
        expect(calls[0] == 2, "A new subscription must restart the stopped scheduler");
        idle();
    }

    private static void reentrantOneShot() {
        int[] calls = {0};
        Choreographer60FpsContent.FrameCallback[] callback = new Choreographer60FpsContent.FrameCallback[1];
        callback[0] = time -> {
            if (++calls[0] < 3) SCHEDULER.post(callback[0]);
        };
        SCHEDULER.post(callback[0]);
        tick(); tick(); tick();
        expect(calls[0] == 3, "Reposting from a one-shot callback must survive queue draining");
        idle();
    }

    private static void persistentRemovalAndNewGroup() {
        int[] calls = {0, 0};
        Runnable[] original = new Runnable[1];
        Runnable[] inserted = new Runnable[1];
        inserted[0] = () -> { ++calls[1]; SCHEDULER.removeFrameCallback(inserted[0]); };
        original[0] = () -> {
            ++calls[0];
            SCHEDULER.removeFrameCallback(original[0]);
            SCHEDULER.addFrameCallback(inserted[0], 30);
        };
        SCHEDULER.addFrameCallback(original[0], 60);
        tick();
        expect(calls[0] == 1 && calls[1] == 0, "Adding a lower FPS group must not shift the dispatch cursor");
        tick(); tick();
        expect(calls[0] == 1 && calls[1] == 1, "The new group must run once at its requested cadence");
        idle();
    }

    private static void cancelledBeforeFirstFrame() {
        Runnable callback = () -> { throw new AssertionError("Cancelled callback ran"); };
        SCHEDULER.addFrameCallback(callback);
        SCHEDULER.removeFrameCallback(callback);
        idle();
        SCHEDULER.addFrameCallbackOnce(callback, 30);
        SCHEDULER.removeFrameCallbackOnce(callback);
        idle();
    }

    private static void repeatedRegistrationKeepsCadence() {
        int[] calls = {0};
        Runnable callback = () -> ++calls[0];
        SCHEDULER.addFrameCallback(callback, 15);
        for (int frame = 0; frame < 9; frame++) {
            tick();
            SCHEDULER.addFrameCallback(callback, 15);
        }
        expect(calls[0] == 3, "Registering again during each draw must preserve 15 FPS cadence");
        SCHEDULER.removeFrameCallback(callback);
        idle();
    }

    private static void persistentSelfRegistration() {
        int[] calls = {0};
        Runnable[] callback = new Runnable[1];
        callback[0] = () -> {
            if (++calls[0] < 3) SCHEDULER.addFrameCallback(callback[0], 15);
            else SCHEDULER.removeFrameCallback(callback[0]);
        };
        SCHEDULER.addFrameCallback(callback[0], 15);
        for (int frame = 0; frame < 9; frame++) tick();
        expect(calls[0] == 3, "A persistent callback must be able to register itself during dispatch");
        idle();
    }

    private static void reentrantInvalidations() {
        View view = new View();
        Drawable drawable = new Drawable();
        view.onInvalidate = () -> { if (view.invalidations == 1) SCHEDULER.postInvalidateView(view); };
        drawable.onInvalidate = () -> { if (drawable.invalidations == 1) SCHEDULER.postInvalidateDrawable(drawable); };
        SCHEDULER.postInvalidateView(view);
        SCHEDULER.postInvalidateDrawable(drawable);
        tick(); tick();
        expect(view.invalidations == 2 && drawable.invalidations == 2, "Invalidation requests made during dispatch must survive");
        idle();
        Drawable slow = new Drawable();
        slow.onInvalidate = () -> { if (slow.invalidations == 1) SCHEDULER.postInvalidateDrawable30fps(slow); };
        SCHEDULER.postInvalidateDrawable30fps(slow);
        tick(); tick(); tick();
        expect(slow.invalidations == 2, "30 FPS invalidations must survive and keep their cadence");
        idle();
    }

    public static void main(String[] args) {
        idle();
        oneShotAndRestart();
        reentrantOneShot();
        persistentRemovalAndNewGroup();
        cancelledBeforeFirstFrame();
        repeatedRegistrationKeepsCadence();
        persistentSelfRegistration();
        reentrantInvalidations();
        System.out.println("Frame scheduler: idle, restart, cancellation, cadence and reentrancy passed");
    }
}
