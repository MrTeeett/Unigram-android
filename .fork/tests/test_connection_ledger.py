#!/usr/bin/env python3

from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
LEDGER = JAVA / "org/unigram/android/network/UnigramNetworkDecisionLedger.java"
ENTRY = JAVA / "org/unigram/shared/contracts/UnigramConnectionLedgerEntry.java"
GATEWAY = JAVA / "org/unigram/android/network/UnigramNetworkGateway.java"
PRIVACY = JAVA / "org/unigram/android/privacy/UnigramPrivacyPolicy.java"
FEATURE = ROOT / ".fork/features/connection-ledger.yml"
HOOKS = ROOT / ".fork/hooks.yml"

APPLICATION = JAVA / "org/telegram/messenger/ApplicationLoader.java"
VOIP = JAVA / "org/telegram/messenger/voip/VoIPDebugToSend.java"
METRICS = JAVA / "org/telegram/ui/Components/chat/ChatActivityMessageMetricsView.java"
PREMIUM = JAVA / "org/telegram/ui/PremiumPreviewFragment.java"
PUSH = JAVA / "org/telegram/messenger/PushListenerController.java"
MESSAGES = JAVA / "org/telegram/messenger/MessagesController.java"
DUAL = JAVA / "org/telegram/ui/Stories/recorder/DualCameraView.java"


def read(path):
    return path.read_text(encoding="utf-8")


def body(source, declaration):
    start = source.index(declaration)
    start = source.index("{", start)
    depth = 0
    for position in range(start, len(source)):
        if source[position] == "{":
            depth += 1
        elif source[position] == "}":
            depth -= 1
            if depth == 0:
                return source[start + 1:position]
    raise AssertionError("unterminated block: " + declaration)


def yaml_list(source, key):
    match = re.search(rf"(?m)^{re.escape(key)}:\n((?:  - [^\n]+\n)+)", source)
    return [] if match is None else [
        line.removeprefix("  - ") for line in match.group(1).splitlines()
    ]


class NetworkDecisionLedgerTests(unittest.TestCase):
    def test_ledger_stores_only_imported_shared_entries(self):
        source = read(LEDGER)
        self.assertIn("import org.unigram.shared.contracts.UnigramConnectionLedgerEntry;", source)
        self.assertIn("ArrayDeque<UnigramConnectionLedgerEntry>", source)
        self.assertIn("List<UnigramConnectionLedgerEntry> snapshot()", source)
        self.assertNotIn("class Entry", source)
        self.assertNotIn("enum Route", source)

    def test_generated_normalizer_is_used_under_the_lock(self):
        record = body(read(LEDGER), "static void recordAttempt(")
        self.assertIn("synchronized (LOCK)", record)
        self.assertIn("UnigramConnectionLedgerEntry.normalize(", record)
        self.assertIn("System.currentTimeMillis() / 1000L", record)
        self.assertIn("if (!normalized.accepted())", record)
        self.assertLess(record.index("if (!normalized.accepted())"), record.index("nextSequence++"))
        self.assertEqual(1, record.count("ENTRIES.addLast(normalized.entry())"))
        self.assertLess(record.index("ENTRIES.addLast(normalized.entry())"), record.index("nextSequence++"))

    def test_generated_capacity_controls_fifo_snapshot_and_clear(self):
        source = read(LEDGER)
        self.assertIn("new ArrayDeque<>(UnigramConnectionLedgerEntry.CAPACITY)", source)
        record = body(source, "static void recordAttempt(")
        self.assertIn("ENTRIES.size() > UnigramConnectionLedgerEntry.CAPACITY", record)
        self.assertLess(record.index("ENTRIES.addLast("), record.index("ENTRIES.removeFirst()"))
        snapshot = body(source, "public static List<UnigramConnectionLedgerEntry> snapshot()")
        self.assertIn("new ArrayList<>(ENTRIES)", snapshot)
        self.assertIn("Collections.unmodifiableList", snapshot)
        clear = body(source, "public static void clear()")
        self.assertIn("ENTRIES.clear()", clear)
        self.assertIn("nextSequence = 1L", clear)

    def test_optional_category_is_part_of_the_gateway_request(self):
        gateway = read(GATEWAY)
        request = body(gateway, "private static UnigramNetworkPolicy.Request catalogDefaultRequest(")
        self.assertIn("purpose != null && purpose.defaultEnabled() && enabledByCaller", request)
        pure = body(gateway, "public static boolean isOptionalTelemetryTransportAllowed(")
        attempt = body(gateway, "public static boolean isOptionalTelemetryTransportAttemptAllowed(")
        self.assertIn("categoryAllowed,\n                true,", pure)
        self.assertIn("categoryAllowed,\n                true,", attempt)
        self.assertIn("return evaluate(", pure)
        self.assertIn("return evaluateAttempt(", attempt)

        privacy = read(PRIVACY)
        for declaration, gateway_call in (
                ("public static boolean isOptionalTelemetryAllowed(",
                 "isOptionalTelemetryTransportAllowed(category, categoryAllowed)"),
                ("public static boolean isOptionalTelemetryAttemptAllowed(",
                 "isOptionalTelemetryTransportAttemptAllowed(category, categoryAllowed)")):
            decision = body(privacy, declaration)
            self.assertIn(gateway_call, decision)
            self.assertIn("return categoryAllowed && transportAllowed;", decision)

    def test_disabled_optional_mtproto_is_denied_before_route_processing(self):
        policy = read(JAVA / "org/unigram/shared/contracts/UnigramNetworkPolicy.java")
        self.assertLess(policy.index("if (!request.enabled)"), policy.index("request.route.equals(\"none\")"))
        gateway = read(GATEWAY)
        self.assertIn("categoryAllowed", body(
            gateway, "public static boolean isOptionalTelemetryTransportAttemptAllowed("))

    def test_attempt_boundaries_match_actual_network_work(self):
        attempt = "UnigramPrivacyPolicy.isOptionalTelemetryAttemptAllowed("
        pure = "UnigramPrivacyPolicy.isOptionalTelemetryAllowed("
        self.assertEqual(2, read(APPLICATION).count(attempt))
        self.assertEqual(1, read(VOIP).count(attempt))
        self.assertEqual(4, read(PREMIUM).count(attempt))
        self.assertEqual(1, read(PUSH).count(attempt))
        self.assertEqual(0, read(MESSAGES).count(attempt))
        self.assertEqual(1, read(DUAL).count(attempt))

        self.assertNotIn("void logDeviceStats()", read(MESSAGES))
        dual = body(read(DUAL), "private void log(boolean success)")
        self.assertLess(dual.index("collectDeviceStats"), dual.index(attempt))

        push = body(read(PUSH), "private static void sendRegistrationToServerInternal(")
        self.assertEqual(1, push.count(attempt))
        self.assertIn("boolean sendStatAllowed = false;", push)
        self.assertLess(push.index("sendStat = false;"), push.index(attempt))
        self.assertLess(push.index(attempt), push.index("new TLRPC.TL_help_saveAppLog()"))
        self.assertLess(push.index("sendStatAllowed = false;", push.index(attempt)),
                        push.index("new TLRPC.TL_help_saveAppLog()"))
        self.assertIn("registerForPush(pushType, token)", push)

        metrics = read(METRICS)
        self.assertEqual(1, metrics.count(attempt))
        self.assertEqual(3, metrics.count(pure))
        for declaration, following in (
                ("public void finish()", "pendingMetrics.add("),
                ("private void processCurrentFrame()", "watchers.put("),
                ("protected void onAttachedToWindow()", "addOnPreDrawListener")):
            method = body(metrics, declaration)
            self.assertIn(pure, method)
            self.assertLess(method.index(pure), method.index(following))
        flush = body(metrics, "private void flushImpl()")
        self.assertLess(flush.index("if (!pendingMetrics.isEmpty())"), flush.index(attempt))
        self.assertLess(flush.index(attempt), flush.index("new TLRPC.TL_messages_reportReadMetrics()"))


class NetworkDecisionLedgerMetadataTests(unittest.TestCase):
    def test_manifest_uses_foundation_for_the_imported_entry(self):
        feature = read(FEATURE)
        self.assertEqual(
            {".fork/features/connection-ledger.yml", ".fork/tests/test_connection_ledger.py",
             LEDGER.relative_to(ROOT).as_posix()},
            set(yaml_list(feature, "owned_paths")),
        )
        self.assertEqual(["feature: unigram-foundation"], yaml_list(feature, "dependencies"))
        self.assertIn("external_endpoints: []", feature)

    def test_registered_hooks_accept_the_ledger_without_new_upstream_paths(self):
        hooks = read(HOOKS)
        expected = {
            "optional-telemetry-crash-gateway", "optional-telemetry-call-debug",
            "optional-telemetry-read-metrics", "optional-telemetry-premium-app-log",
            "optional-telemetry-push-app-log",
            "optional-telemetry-dual-camera-app-log",
        }
        for hook_id in expected:
            block = next(block for block in re.split(r"(?m)^  - id: ", hooks)[1:]
                         if block.startswith(hook_id + "\n"))
            self.assertIn("- connection-ledger", block)
            self.assertIn("- connection-ledger-static-regression", block)


if __name__ == "__main__":
    unittest.main()
