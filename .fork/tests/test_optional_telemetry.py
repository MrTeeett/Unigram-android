#!/usr/bin/env python3

from pathlib import Path
import json
import re
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
POLICY = JAVA / "org/unigram/android/privacy/UnigramPrivacyPolicy.java"
NETWORK_GATEWAY = JAVA / "org/unigram/android/network/UnigramNetworkGateway.java"
TELEMETRY = JAVA / "org/unigram/shared/contracts/UnigramTelemetryCategory.java"

APPLICATION_LOADER = JAVA / "org/telegram/messenger/ApplicationLoader.java"
FILE_LOG = JAVA / "org/telegram/messenger/FileLog.java"
VOIP_DEBUG = JAVA / "org/telegram/messenger/voip/VoIPDebugToSend.java"
FEED_REPORTS = JAVA / "org/telegram/messenger/FeedReports.java"
READ_METRICS = (
    JAVA
    / "org/telegram/ui/Components/chat/ChatActivityMessageMetricsView.java"
)
PREMIUM = JAVA / "org/telegram/ui/PremiumPreviewFragment.java"
PUSH = JAVA / "org/telegram/messenger/PushListenerController.java"
MESSAGES = JAVA / "org/telegram/messenger/MessagesController.java"
DUAL_CAMERA = JAVA / "org/telegram/ui/Stories/recorder/DualCameraView.java"
HOCKEY_LOADER = (
    ROOT
    / "TMessagesProj_AppHockeyApp/src/main/java/org/telegram/messenger/ApplicationLoaderImpl.java"
)
HOCKEY_MANIFEST = ROOT / "TMessagesProj_AppHockeyApp/src/main/AndroidManifest.xml"


def read(path):
    return path.read_text(encoding="utf-8")


def upstream_baseline():
    return json.loads(read(ROOT / ".fork/upstream.json"))["integrated"]["commit"]


def method_body(source, declaration):
    declaration_start = source.index(declaration)
    body_start = source.index("{", declaration_start)
    depth = 0
    for position in range(body_start, len(source)):
        if source[position] == "{":
            depth += 1
        elif source[position] == "}":
            depth -= 1
            if depth == 0:
                return source[body_start + 1:position]
    raise AssertionError("unterminated method: " + declaration)


class OptionalTelemetryPolicyTests(unittest.TestCase):
    POLICY_CALL = "UnigramPrivacyPolicy.isOptionalTelemetryAttemptAllowed("

    def test_policy_is_explicit_and_fail_closed(self):
        policy = read(POLICY)
        generated = read(TELEMETRY)
        categories = (
            "CALL_DEBUG_UPLOAD",
            "CRASH_REPORT_UPLOAD",
            "PREMIUM_APP_LOG",
            "READ_METRICS",
        )
        self.assertIn("DEFAULT_ALLOWED = false", generated)
        self.assertIn("UNKNOWN_CATEGORY_ALLOWED = false", generated)
        for category in categories:
            self.assertIn("case " + category + ":", policy)
            self.assertIn(category + '("', generated)
        self.assertIn("return UnigramTelemetryCategory.DEFAULT_ALLOWED;", policy)
        self.assertIn("return UnigramTelemetryCategory.UNKNOWN_CATEGORY_ALLOWED;", policy)

    def test_required_telegram_protocol_is_separate_from_optional_telemetry(self):
        policy = read(POLICY)
        boundary = method_body(
            policy,
            "public static boolean isMandatoryTelegramProtocol(",
        )
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_BOOTSTRAP", boundary)
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_MTPROTO", boundary)
        gateway = read(NETWORK_GATEWAY)
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_BOOTSTRAP", gateway)
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_MTPROTO", gateway)

        transport_path = "TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java"
        baseline_transport = subprocess.run(
            [
                "git",
                "show",
                upstream_baseline() + ":" + transport_path,
            ],
            cwd=ROOT,
            check=True,
            capture_output=True,
            text=True,
        ).stdout
        current_transport = read(ROOT / transport_path)
        # General owns DNS, init metadata and IP strategy; it must not put
        # optional-telemetry gates on mandatory Telegram protocol requests.
        ipv6_hook = 'if (!hasIpv4 || org.unigram.android.settings.UnigramGeneralSettings.bool("IPv6")) {'
        self.assertEqual(1, current_transport.count(ipv6_hook))
        self.assertIn("id: unigram-general-tgnet-connectionsmanager", read(ROOT / ".fork/hooks.yml"))
        self.assertNotIn("UnigramPrivacyPolicy", current_transport)
        self.assertNotIn("UnigramTelemetryCategory", current_transport)
        self.assertNotIn("isOptionalTelemetryAttemptAllowed", current_transport)
        for declaration in re.findall(r"(?m)^    public static native [^;]+;", baseline_transport):
            self.assertIn(declaration, current_transport, "native Telegram ABI changed")

        baseline_messages = subprocess.run(
            ["git", "show", upstream_baseline() + ":" + MESSAGES.relative_to(ROOT).as_posix()],
            cwd=ROOT, check=True, capture_output=True, text=True,
        ).stdout
        declaration = "public SponsoredMessagesInfo getSponsoredMessages(long dialogId)"
        current_messages = read(MESSAGES)
        sponsored = method_body(current_messages, declaration)
        presentation_guard = '        if (org.unigram.android.settings.UnigramPremiumSettings.get(currentAccount).has(org.unigram.shared.contracts.UnigramLocalPremium.HIDE_SPONSORED)) return null;\n'
        self.assertEqual(1, sponsored.count(presentation_guard))
        self.assertEqual(method_body(baseline_messages, declaration), sponsored.replace(presentation_guard, ""))
        self.assertNotIn("UnigramPrivacyPolicy", current_messages)

    def test_appcenter_start_and_error_upload_are_both_guarded(self):
        source = read(APPLICATION_LOADER)
        for declaration, downstream_call in (
            ("public static void startAppCenter(Activity context)", "startAppCenterInternal(context)"),
            ("public static void appCenterLog(Throwable e)", "appCenterLogInternal(e)"),
        ):
            body = method_body(source, declaration)
            marker = "UnigramTelemetryCategory.CRASH_REPORT_UPLOAD"
            self.assertLess(body.index(marker), body.index(downstream_call))

        flavor = read(HOCKEY_LOADER)
        for actual_sdk_operation in (
            "setCrashlyticsCollectionEnabled(true)",
            "AppCenter.start(",
            "FirebaseCrashlytics.getInstance().recordException(e)",
            "Crashes.trackError(e)",
        ):
            self.assertIn(actual_sdk_operation, flavor)

        manifest = read(HOCKEY_MANIFEST)
        self.assertRegex(
            manifest,
            r'android:name="firebase_crashlytics_collection_enabled"\s+'
            r'android:value="false"',
        )

    def test_crash_sdk_operations_match_the_locked_shared_contract(self):
        lock = json.loads(read(ROOT / ".fork/contracts.lock.json"))
        shared = ROOT.parent / "nx-shared"
        catalog = json.loads(subprocess.run(
            [
                "git",
                "show",
                lock["source"]["commit"] + ":catalogs/telemetry-policy.v1.json",
            ],
            cwd=shared,
            check=True,
            capture_output=True,
            text=True,
        ).stdout)
        crash = next(
            item
            for item in catalog["categories"]
            if item["wireName"] == "CrashReportUpload"
        )
        self.assertEqual(
            {
                "appcenter.start",
                "appcenter.trackError",
                "firebase.recordException",
                "firebase.setCrashlyticsCollectionEnabled",
            },
            set(crash["upstreamOperations"]),
        )
        feature = read(ROOT / ".fork/features/optional-telemetry.yml")
        for operation in crash["upstreamOperations"]:
            self.assertIn("  - " + operation, feature)

    def test_local_crash_capture_is_not_removed(self):
        file_log_diff = subprocess.run(
            [
                "git",
                "diff",
                upstream_baseline(),
                "--",
                FILE_LOG.relative_to(ROOT),
            ],
            cwd=ROOT,
            check=True,
            capture_output=True,
            text=True,
        ).stdout
        self.assertEqual("", file_log_diff)

        file_log = read(FILE_LOG)
        error_body = method_body(
            file_log,
            "public static void e(final Throwable e, boolean logToAppCenter)",
        )
        self.assertIn("AndroidUtilities.appCenterLog(e);", error_body)
        self.assertIn("ensureInitied();", error_body)
        self.assertLess(
            error_body.index("AndroidUtilities.appCenterLog(e);"),
            error_body.index("ensureInitied();"),
        )

    def test_call_debug_capture_remains_local_and_upload_is_denied(self):
        source = read(VOIP_DEBUG)
        push = method_body(source, "public void push(")
        done = method_body(source, "public void done(")
        self.assertIn("state.debugLog = getStringFromFile(", push)
        self.assertIn("pending.put(callId, data);", push)
        self.assertNotIn(self.POLICY_CALL, push)
        marker = "UnigramTelemetryCategory.CALL_DEBUG_UPLOAD"
        self.assertLess(done.index(marker), done.index("new TLMethod_phone_saveCallDebug()"))
        self.assertLess(done.index(marker), done.index("new TLMethod_phone_saveCallLog()"))

    def test_read_metrics_are_denied_before_collection_and_upload(self):
        source = read(READ_METRICS)
        marker = "UnigramTelemetryCategory.READ_METRICS"
        pure = "UnigramPrivacyPolicy.isOptionalTelemetryAllowed("
        attempt = "UnigramPrivacyPolicy.isOptionalTelemetryAttemptAllowed("
        attached = method_body(source, "protected void onAttachedToWindow()")
        self.assertLess(attached.index(pure + marker), attached.index("addOnPreDrawListener"))
        self.assertLess(source.index(pure + marker), source.index("new FeedReports.Reads("))
        reports = read(FEED_REPORTS)
        self.assertIn(pure + marker, reports)
        add = method_body(reports, "public void add(FeedTelemetry.Metric metric)")
        self.assertLess(add.index("!metricsAllowed()"), add.index("pending.add("))
        flush = method_body(reports, "private void flush()")
        self.assertLess(flush.index(attempt + marker), flush.index("new TLMethod_messages_reportReadMetrics"))
        send = method_body(reports, "public Runnable send(List<FeedTelemetry.Event>")
        self.assertLess(send.index(attempt + marker), send.index("new TLMethod_messages_reportFeedEvents"))
        self.assertIn("!batch.get(0).isCall()", send)

    def test_every_live_help_save_app_log_creator_is_guarded(self):
        marker = "UnigramPrivacyPolicy.isOptionalTelemetryAttemptAllowed(UnigramTelemetryCategory.PREMIUM_APP_LOG)"
        expected = {
            PREMIUM: 4,
            PUSH: 1,
            DUAL_CAMERA: 1,
        }
        found = {}
        telegram_root = JAVA / "org/telegram"
        for path in telegram_root.rglob("*.java"):
            count = read(path).count("new TLMethod_help_saveAppLog()")
            if count:
                found[path] = count
        self.assertEqual(expected, found)
        for path, constructors in expected.items():
            source = read(path)
            expected_guards = 1 if path == PUSH else constructors
            self.assertEqual(expected_guards, source.count(self.POLICY_CALL), path)

    def test_mandatory_push_registration_and_dual_camera_remain_reachable(self):
        push = method_body(read(PUSH), "private static void sendRegistrationToServerInternal(")
        marker = "UnigramTelemetryCategory.PREMIUM_APP_LOG"
        registration = "registerForPush(pushType, token)"
        self.assertLess(push.index(marker), push.index(registration))
        self.assertNotIn("return;", push[push.index(marker):push.index(registration)])

        dual = method_body(read(DUAL_CAMERA), "private void log(boolean success)")
        self.assertIn(marker, dual)
        self.assertIn("ApplicationLoader.logDualCamera(success, vendor);", dual)


class OptionalTelemetryMetadataTests(unittest.TestCase):
    EXPECTED_HOOKS = {
        "optional-telemetry-crash-gateway": APPLICATION_LOADER.relative_to(ROOT).as_posix(),
        "optional-telemetry-crashlytics-auto-init": HOCKEY_MANIFEST.relative_to(ROOT).as_posix(),
        "optional-telemetry-call-debug": VOIP_DEBUG.relative_to(ROOT).as_posix(),
        "optional-telemetry-feed-reports": FEED_REPORTS.relative_to(ROOT).as_posix(),
        "optional-telemetry-read-metrics": READ_METRICS.relative_to(ROOT).as_posix(),
        "optional-telemetry-premium-app-log": PREMIUM.relative_to(ROOT).as_posix(),
        "optional-telemetry-push-app-log": PUSH.relative_to(ROOT).as_posix(),
        "optional-telemetry-dual-camera-app-log": DUAL_CAMERA.relative_to(ROOT).as_posix(),
    }

    def test_hook_registry_has_budget_and_acceptance_for_every_touch(self):
        hooks = read(ROOT / ".fork/hooks.yml")
        blocks = re.split(r"(?m)^  - id: ", hooks)[1:]
        actual = {}
        for block in blocks:
            hook_id = block.splitlines()[0]
            path_match = re.search(r"(?m)^    path: (.+)$", block)
            self.assertIsNotNone(path_match, hook_id)
            self.assertIn("\n    budget:\n", block, hook_id)
            self.assertIn("\n    acceptance:\n", block, hook_id)
            actual[hook_id] = path_match.group(1)
        for hook_id, expected_path in self.EXPECTED_HOOKS.items():
            self.assertEqual(expected_path, actual.get(hook_id), hook_id)

    def test_upstream_touches_stay_within_registered_budgets(self):
        hooks = read(ROOT / ".fork/hooks.yml")
        blocks = {
            block.splitlines()[0]: block
            for block in re.split(r"(?m)^  - id: ", hooks)[1:]
        }
        total_hunks = 0
        total_added_lines = 0
        for hook_id in self.EXPECTED_HOOKS:
            block = blocks[hook_id]
            path = re.search(r"(?m)^    path: (.+)$", block).group(1)
            max_hunks = int(re.search(r"(?m)^      max_hunks: (\d+)$", block).group(1))
            max_added = int(
                re.search(r"(?m)^      max_added_lines: (\d+)$", block).group(1)
            )
            self.assertEqual(1, hooks.count("    path: " + path + "\n"))
            diff = subprocess.run(
                [
                    "git",
                    "diff",
                    "--unified=0",
                    upstream_baseline(),
                    "--",
                    path,
                ],
                cwd=ROOT,
                check=True,
                capture_output=True,
                text=True,
            ).stdout
            hunks = len(re.findall(r"(?m)^@@ ", diff))
            added = sum(
                1
                for line in diff.splitlines()
                if line.startswith("+") and not line.startswith("+++")
            )
            self.assertLessEqual(hunks, max_hunks, hook_id)
            self.assertLessEqual(added, max_added, hook_id)
            total_hunks += hunks
            total_added_lines += added

        feature = read(ROOT / ".fork/features/optional-telemetry.yml")
        max_files = int(re.search(r"(?m)^  max_files: (\d+)$", feature).group(1))
        max_hunks = int(re.search(r"(?m)^  max_hunks: (\d+)$", feature).group(1))
        max_added = int(re.search(r"(?m)^  max_added_lines: (\d+)$", feature).group(1))
        self.assertLessEqual(len(self.EXPECTED_HOOKS), max_files)
        self.assertLessEqual(total_hunks, max_hunks)
        self.assertLessEqual(total_added_lines, max_added)

    def test_feature_manifest_tracks_scope_and_runtime_acceptance(self):
        feature = read(ROOT / ".fork/features/optional-telemetry.yml")
        for hook_id, path in self.EXPECTED_HOOKS.items():
            self.assertIn("  - " + hook_id, feature)
            self.assertIn("  - " + path, feature)
        self.assertIn("max_files: 8", feature)
        for acceptance in (
            "crash-upload-runtime-deny",
            "call-debug-runtime-deny",
            "read-metrics-runtime-deny",
            "app-log-runtime-deny",
            "telegram-core-runtime-smoke",
        ):
            self.assertIn("id: " + acceptance, feature)


if __name__ == "__main__":
    unittest.main()
