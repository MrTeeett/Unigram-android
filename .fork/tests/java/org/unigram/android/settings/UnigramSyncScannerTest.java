package org.unigram.android.settings;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;

public final class UnigramSyncScannerTest {
    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
    }
    private static ScannerLifecycle scanner() {
        AndroidUtilities.queue.clear(); AndroidUtilities.timers.clear();
        ApplicationLoader.mainInterfacePaused = false;
        ScannerLifecycle value = new ScannerLifecycle();
        value.stopScanner(); value.scanSheet = new ScannerLifecycle.BottomSheet();
        return value;
    }
    public static void main(String[] args) {
        ScannerLifecycle stopped = scanner();
        int old = stopped.scanGeneration;
        stopped.stopScanner();
        stopped.handleScanResult(old, "late");
        check(stopped.scanResult == null && AndroidUtilities.timers.isEmpty(), "closed camera cannot queue a late result");
        ScannerLifecycle.BottomSheet current = new ScannerLifecycle.BottomSheet();
        stopped.scanSheet = current;
        stopped.dismissed(old);
        check(stopped.scanSheet == current, "old camera dismissal preserves new camera ownership");
        stopped.stopScanner();
        check(current.dismissals == 1, "pause can still dismiss the current camera");

        ScannerLifecycle normal = scanner();
        int generation = normal.scanGeneration;
        normal.handleScanResult(generation, "expected");
        normal.handleScanResult(generation, "duplicate");
        normal.dismissed(generation);
        AndroidUtilities.advance(250);
        check(normal.accepted.equals(java.util.List.of("expected")), "natural scanner dismissal still delivers exactly one result");
        normal.handleScanResult(generation, "late duplicate");
        check(normal.scanResult == null && AndroidUtilities.timers.isEmpty(), "completed scanner cannot deliver again");

        ScannerLifecycle replaced = scanner();
        int first = replaced.scanGeneration;
        replaced.handleScanResult(first, "old");
        Runnable dequeued = replaced.scanResult;
        replaced.stopScanner();
        replaced.scanSheet = new ScannerLifecycle.BottomSheet();
        replaced.handleScanResult(replaced.scanGeneration, "new");
        Runnable pending = replaced.scanResult;
        dequeued.run();
        check(replaced.scanResult == pending, "already dequeued old callback cannot clear the new callback");
        AndroidUtilities.advance(250);
        check(replaced.accepted.equals(java.util.List.of("new")), "only the replacement scan is applied");

        ScannerLifecycle paused = scanner();
        paused.handleScanResult(paused.scanGeneration, "paused");
        ApplicationLoader.mainInterfacePaused = true;
        AndroidUtilities.advance(250);
        check(paused.accepted.isEmpty(), "background application cannot apply a scan");
        paused.stopScanner();
        System.out.println("Scanner lifecycle: late delivery, dismissal ownership, cancellation and natural success PASS");
    }
}
