package org.unigram.android.network;

import org.unigram.shared.contracts.UnigramConnectionLedgerEntry;
import org.unigram.shared.contracts.UnigramNetworkPolicy;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Process-local, redacted history of actual network-policy decisions.
 *
 * <p>Entries deliberately contain no request payload, URL, host, query,
 * header, token, credential or user identifier. Request strings are never
 * copied directly: every persisted value is resolved through a closed
 * contract allowlist or replaced with a fixed sentinel.</p>
 */
public final class UnigramNetworkDecisionLedger {
    private static final String NO_REASON = "none";

    private static final Object LOCK = new Object();
    private static final ArrayDeque<UnigramConnectionLedgerEntry> ENTRIES =
            new ArrayDeque<>(UnigramConnectionLedgerEntry.CAPACITY);
    private static long nextSequence = 1L;

    public static final class Summary {
        private final int entryCount;
        private final String lastReason;

        private Summary(int entryCount, String lastReason) {
            this.entryCount = entryCount;
            this.lastReason = lastReason;
        }

        public int entryCount() {
            return entryCount;
        }

        public String lastReason() {
            return lastReason;
        }
    }

    private UnigramNetworkDecisionLedger() {
    }

    static void recordAttempt(
            UnigramNetworkPolicy.Request request,
            UnigramNetworkPolicy.Result result) {
        synchronized (LOCK) {
            final UnigramConnectionLedgerEntry.NormalizationResult normalized =
                    UnigramConnectionLedgerEntry.normalize(
                            nextSequence,
                            System.currentTimeMillis() / 1000L,
                            request == null ? null : request.purpose,
                            request == null ? null : request.endpointClass,
                            request == null ? null : request.route,
                            result == null || result.decision() == null
                                    ? null
                                    : result.decision().wireName(),
                            result == null || result.reason() == null
                                    ? null
                                    : result.reason().wireName());
            if (!normalized.accepted()) {
                return;
            }
            ENTRIES.addLast(normalized.entry());
            nextSequence++;
            if (ENTRIES.size() > UnigramConnectionLedgerEntry.CAPACITY) {
                ENTRIES.removeFirst();
            }
        }
    }

    public static List<UnigramConnectionLedgerEntry> snapshot() {
        synchronized (LOCK) {
            return Collections.unmodifiableList(new ArrayList<>(ENTRIES));
        }
    }

    public static Summary summary() {
        synchronized (LOCK) {
            final UnigramConnectionLedgerEntry last = ENTRIES.peekLast();
            return new Summary(
                    ENTRIES.size(),
                    last == null ? NO_REASON : last.reason().wireName());
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            ENTRIES.clear();
            nextSequence = 1L;
        }
    }

}
