#!/usr/bin/env python3

import hashlib
import json
from pathlib import Path
import re
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
GATEWAY = JAVA / "org/unigram/android/network/UnigramNetworkGateway.java"
PRIVACY = JAVA / "org/unigram/android/privacy/UnigramPrivacyPolicy.java"
PURPOSES = JAVA / "org/unigram/shared/contracts/UnigramNetworkPurpose.java"
POLICY = JAVA / "org/unigram/shared/contracts/UnigramNetworkPolicy.java"
FEATURE = ROOT / ".fork/features/network-policy.yml"
OPTIONAL_TELEMETRY_FEATURE = ROOT / ".fork/features/optional-telemetry.yml"
LOCK = ROOT / ".fork/contracts.lock.json"


def read(path):
    return path.read_text(encoding="utf-8")


def load_json(path):
    with path.open(encoding="utf-8") as source:
        return json.load(source)


def canonical_digest(value):
    payload = json.dumps(
        value,
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    ).encode("utf-8")
    return hashlib.sha256(payload).hexdigest()


def shared_file(relative_path):
    commit = load_json(LOCK)["source"]["commit"]
    return subprocess.run(
        ["git", "show", commit + ":" + relative_path],
        cwd=ROOT.parent / "nx-shared",
        check=True,
        capture_output=True,
        text=True,
    ).stdout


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


def yaml_list(source, key):
    match = re.search(
        rf"(?m)^{re.escape(key)}:\n((?:  - [^\n]+\n)+)",
        source,
    )
    if not match:
        return []
    return [
        line.removeprefix("  - ")
        for line in match.group(1).splitlines()
        if line.startswith("  - ")
    ]


def purpose_symbols():
    entries = re.findall(
        r'^\s*([A-Z][A-Z0-9_]*)\("([A-Z][A-Za-z0-9]+)", "[^"]+", '
        r'(true|false), "[^"]+", (?:true|false), "([a-z][a-z0-9_]*)"',
        read(PURPOSES),
        re.MULTILINE,
    )
    return {
        wire_name: {
            "symbol": symbol,
            "defaultEnabled": enabled == "true",
            "endpointClass": endpoint_class,
        }
        for symbol, wire_name, enabled, endpoint_class in entries
    }


def telemetry_transport_map():
    body = method_body(
        read(GATEWAY),
        "static UnigramNetworkPurpose optionalTelemetryTransportPurpose(",
    )
    result = {}
    pending = []
    for line in body.splitlines():
        case = re.search(r"case ([A-Z][A-Z0-9_]*):", line)
        if case:
            pending.append(case.group(1))
            continue
        returned = re.search(r"return UnigramNetworkPurpose\.([A-Z][A-Z0-9_]*);", line)
        if returned:
            for category in pending:
                result[category] = returned.group(1)
            pending = []
    return result


class AndroidNetworkGatewayTests(unittest.TestCase):
    def test_imported_policy_is_bound_to_the_locked_golden_vectors(self):
        vectors = json.loads(shared_file("vectors/network-policy.v1.json"))
        generated = read(POLICY)
        embedded = re.search(
            r'GOLDEN_VECTORS_SHA256 = "([0-9a-f]{64})"',
            generated,
        )
        self.assertIsNotNone(embedded)
        self.assertEqual(canonical_digest(vectors), embedded.group(1))

        cases = {case["name"]: case["expected"] for case in vectors["cases"]}
        self.assertEqual(
            {"decision": "allow", "reason": "allowed"},
            cases["Telegram MTProto is allowed on the selected route"],
        )
        self.assertEqual(
            {"decision": "allow", "reason": "allowed"},
            cases["Telegram bootstrap may use the configured proxy"],
        )
        self.assertEqual(
            {"decision": "deny", "reason": "proxy_required"},
            cases["strict proxy-only rejects direct MTProto"],
        )
        self.assertEqual(
            {"decision": "deny", "reason": "implicit_fallback_forbidden"},
            cases["local failure cannot fall back to cloud translation"],
        )
        self.assertEqual(
            {"decision": "deny", "reason": "disabled"},
            cases["crash upload is denied by default"],
        )
        self.assertEqual(
            {"decision": "deny", "reason": "unknown_purpose"},
            cases["unknown purpose is fail-closed"],
        )

    def test_gateway_separates_pure_evaluation_from_recorded_attempts(self):
        source = read(GATEWAY)
        evaluate = method_body(
            source,
            "public static UnigramNetworkPolicy.Result evaluate(",
        )
        self.assertEqual(
            "return UnigramNetworkPolicy.evaluate(request);",
            " ".join(evaluate.split()),
        )
        self.assertNotIn("recordAttempt", evaluate)

        attempt = method_body(
            source,
            "public static UnigramNetworkPolicy.Result evaluateAttempt(",
        )
        self.assertEqual(1, attempt.count("evaluate(request)"))
        self.assertEqual(1, attempt.count("UnigramNetworkDecisionLedger.recordAttempt("))
        self.assertLess(
            attempt.index("evaluate(request)"),
            attempt.index("UnigramNetworkDecisionLedger.recordAttempt("),
        )
        for forbidden in (
            "ConnectionsManager",
            "sendRequest(",
            "HttpURLConnection",
            "OkHttp",
            "http://",
            "https://",
        ):
            self.assertNotIn(forbidden, source)

    def test_catalog_default_adapter_does_not_invent_grants_or_endpoints(self):
        body = method_body(
            read(GATEWAY),
            "private static UnigramNetworkPolicy.Request catalogDefaultRequest(",
        )
        normalized = " ".join(body.split()).replace("Request( ", "Request(")
        expected_arguments = (
            "UnigramNetworkPolicy.POLICY_VERSION, "
            "purpose == null ? null : purpose.wireName(), "
            "purpose != null && purpose.defaultEnabled() && enabledByCaller, "
            "false, false, false, false, false, "
            "purpose == null ? null : purpose.endpointClass(), "
            "false, proxyOnly, "
            "selectedRoute == null ? null : selectedRoute.wireName(), false"
        )
        self.assertIn("new UnigramNetworkPolicy.Request(" + expected_arguments + ")", normalized)
        for endpoint in purpose_symbols().values():
            self.assertNotIn('"' + endpoint["endpointClass"] + '"', body)

    def test_telemetry_transport_mapping_matches_the_locked_shared_catalog(self):
        catalog = json.loads(shared_file("catalogs/telemetry-policy.v1.json"))
        purposes = purpose_symbols()
        expected = {
            category["symbol"]: purposes[category["transportPurpose"]]["symbol"]
            for category in catalog["categories"]
            if "android" in category["platforms"]
        }
        self.assertEqual(expected, telemetry_transport_map())
        self.assertEqual("CRASH_REPORT", expected["CRASH_REPORT_UPLOAD"])
        self.assertEqual("TELEGRAM_MTPROTO", expected["PREMIUM_APP_LOG"])

        transport = method_body(
            read(GATEWAY),
            "public static boolean isOptionalTelemetryTransportAllowed(",
        )
        normalized = " ".join(transport.split())
        self.assertIn(
            "evaluate(catalogDefaultRequest( purpose, categoryAllowed, true, "
            "SelectedRoute.NONE)).allowed()",
            normalized,
        )
        self.assertNotIn("SelectedRoute.DIRECT", transport)

        attempt = method_body(
            read(GATEWAY),
            "public static boolean isOptionalTelemetryTransportAttemptAllowed(",
        )
        self.assertIn("evaluateAttempt(catalogDefaultRequest(", attempt)
        self.assertIn("categoryAllowed", attempt)
        self.assertIn("SelectedRoute.NONE", attempt)
        self.assertNotIn("SelectedRoute.DIRECT", attempt)

    def test_optional_telemetry_requires_category_and_transport_allow(self):
        source = read(PRIVACY)
        body = method_body(
            source,
            "public static boolean isOptionalTelemetryAllowed(",
        )
        self.assertIn("isOptionalTelemetryCategoryAllowed(category)", body)
        self.assertIn(
            "UnigramNetworkGateway.isOptionalTelemetryTransportAllowed(category, categoryAllowed)",
            body,
        )
        self.assertIn("return categoryAllowed && transportAllowed;", body)
        self.assertNotIn("categoryAllowed || transportAllowed", body)

        attempt = method_body(
            source,
            "public static boolean isOptionalTelemetryAttemptAllowed(",
        )
        self.assertIn("isOptionalTelemetryCategoryAllowed(category)", attempt)
        self.assertIn(
            "UnigramNetworkGateway.isOptionalTelemetryTransportAttemptAllowed(category, categoryAllowed)",
            attempt,
        )
        self.assertIn("return categoryAllowed && transportAllowed;", attempt)

        category = method_body(
            source,
            "private static boolean isOptionalTelemetryCategoryAllowed(",
        )
        self.assertIn("UnigramTelemetryCategory.DEFAULT_ALLOWED", category)
        self.assertIn("UnigramTelemetryCategory.UNKNOWN_CATEGORY_ALLOWED", category)

    def test_mandatory_telegram_purposes_stay_separate_and_allowed_by_default(self):
        purposes = purpose_symbols()
        self.assertTrue(purposes["TelegramBootstrap"]["defaultEnabled"])
        self.assertTrue(purposes["TelegramMtproto"]["defaultEnabled"])
        catalog = json.loads(shared_file("catalogs/network-purposes.v1.json"))
        allowed_with_no_grants = {
            item["wireName"]
            for item in catalog["purposes"]
            if item["defaultEnabled"]
            and item["authorization"] == "none"
            and not item["requiresConsent"]
            and not item["requiresPreview"]
            and not item["requiresIntegrity"]
        }
        self.assertEqual(
            {"TelegramBootstrap", "TelegramMtproto"},
            allowed_with_no_grants,
        )

        gateway = method_body(
            read(GATEWAY),
            "public static boolean isMandatoryTelegramCatalogDefaultAllowed(",
        )
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_BOOTSTRAP", gateway)
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_MTPROTO", gateway)
        self.assertIn(
            "evaluateCatalogDefaults(purpose, false, SelectedRoute.DIRECT).allowed()",
            " ".join(gateway.split()),
        )
        privacy = method_body(
            read(PRIVACY),
            "public static boolean isMandatoryTelegramProtocol(",
        )
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_BOOTSTRAP", privacy)
        self.assertIn("UnigramNetworkPurpose.TELEGRAM_MTPROTO", privacy)
        self.assertNotIn("UnigramNetworkGateway", privacy)

    def test_null_unknown_and_proxy_bypass_remain_fail_closed(self):
        gateway = read(GATEWAY)
        self.assertIn("purpose == null ? null : purpose.wireName()", gateway)
        self.assertIn("selectedRoute == null ? null : selectedRoute.wireName()", gateway)
        policy = read(POLICY)
        invalid = policy.index("UnigramNetworkDecisionReason.INVALID_REQUEST")
        unknown = policy.index("UnigramNetworkDecisionReason.UNKNOWN_PURPOSE")
        proxy = policy.index("UnigramNetworkDecisionReason.PROXY_REQUIRED")
        allowed = policy.index("UnigramNetworkDecisionReason.ALLOWED")
        self.assertLess(invalid, allowed)
        self.assertLess(unknown, allowed)
        self.assertLess(proxy, allowed)

    def test_non_telegram_clients_reject_unsupported_selected_proxy_types(self):
        for path, constructor in (
            ("org/unigram/android/settings/UnigramSyncHttp.java", "new Proxy(Proxy.Type.SOCKS"),
            ("org/unigram/android/settings/UnigramSyncSetup.java", "new ProxySOCKS5("),
            ("org/unigram/android/transcription/ModelDownloadClient.java", "new Proxy(Proxy.Type.SOCKS"),
        ):
            source = read(JAVA / path)
            guard = source.index("selected.getType() != ProxySettings.Type.SOCKS5")
            route = source.index(constructor)
            self.assertLess(guard, route, path)
            self.assertIn("!selected.isValid()", source[guard:route], path)
            self.assertIn("throw ", source[guard:route], path)
            self.assertIn("SharedConfig.currentProxy.settings", source[:guard], path)


class AndroidNetworkGatewayMetadataTests(unittest.TestCase):
    def test_feature_manifest_owns_only_fork_code_and_declares_no_endpoint(self):
        feature = read(FEATURE)
        self.assertEqual(
            {
                ".fork/features/network-policy.yml",
                ".fork/tests/test_network_policy.py",
                GATEWAY.relative_to(ROOT).as_posix(),
            },
            set(yaml_list(feature, "owned_paths")),
        )
        self.assertEqual(
            [PRIVACY.relative_to(ROOT).as_posix()],
            yaml_list(feature, "integration_paths"),
        )
        self.assertIn("hooks: []", feature)
        self.assertIn("external_endpoints: []", feature)
        self.assertIn("F-PRIV-002", feature)
        self.assertIn("id: network-policy-golden-parity", feature)

    def test_feature_dependencies_match_the_shared_lock(self):
        commit = load_json(LOCK)["source"]["commit"]
        feature = read(FEATURE)
        optional = read(OPTIONAL_TELEMETRY_FEATURE)
        self.assertIn("commit: " + commit, feature)
        self.assertIn("commit: " + commit, optional)
        self.assertIn("feature: unigram-foundation", feature)
        self.assertIn("feature: connection-ledger", feature)
        self.assertIn("feature: network-policy", optional)


if __name__ == "__main__":
    unittest.main()
