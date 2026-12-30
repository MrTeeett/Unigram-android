#!/usr/bin/env python3

import hashlib
import itertools
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CONTRACTS = ROOT / ".fork/contracts"
JAVA_ROOT = ROOT / "TMessagesProj/src/main/java"
RESOLVER = JAVA_ROOT / "org/unigram/android/features/UnigramFeatureResolver.java"
CAPABILITY_IDS = JAVA_ROOT / "org/unigram/shared/contracts/UnigramCapabilityId.java"
TELEMETRY_CATEGORY = (
    JAVA_ROOT / "org/unigram/shared/contracts/UnigramTelemetryCategory.java"
)


def load_json(path):
    with path.open(encoding="utf-8") as source:
        return json.load(source)


def sha256(path):
    return hashlib.sha256(path.read_bytes().replace(b"\r\n", b"\n")).hexdigest()


def reference_resolve(
        strategy,
        server_entitled,
        local_implemented,
        alternative_implemented):
    if strategy == "local":
        return "Local" if local_implemented else "Unavailable"
    if strategy == "server_only":
        return "Server" if server_entitled else "Unavailable"
    if strategy == "server_or_local":
        if server_entitled:
            return "Server"
        return "Local" if local_implemented else "Unavailable"
    if strategy == "server_or_alternative":
        if server_entitled:
            return "Server"
        return "Alternative" if alternative_implemented else "Unavailable"
    return "Unavailable"


class SharedContractTests(unittest.TestCase):
    EXPECTED_RESOLVER_SHA256 = (
        "7a2324b67e4dd2521ab7ceed7eff69c19717c02b21df56a819c3e34d18f8d775"
    )
    EXPECTED_LOCKED_PATHS = {
        ".fork/contracts/capabilities.v1.json",
        ".fork/contracts/capability-resolution.v1.json",
        ".fork/contracts/translation-providers.v1.json",
        ".fork/schemas/capability-catalog.schema.json",
        ".fork/schemas/settings-v1.schema.json",
        ".fork/schemas/translation-provider-catalog.schema.json",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramCapabilityId.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramCapabilityResolution.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramConnectionLedgerEntry.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramNetworkDecision.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramNetworkDecisionReason.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramNetworkPolicy.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramNetworkPurpose.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramTelemetryCategory.java",
        "TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramTranslationProviderId.java",
    }

    @classmethod
    def setUpClass(cls):
        cls.catalog = load_json(CONTRACTS / "capabilities.v1.json")
        cls.vectors = load_json(CONTRACTS / "capability-resolution.v1.json")
        cls.lock = load_json(ROOT / ".fork/contracts.lock.json")
        cls.resolver_source = RESOLVER.read_text(encoding="utf-8")

    def test_contract_snapshots_match_locked_hashes(self):
        self.assertEqual(1, self.lock["schemaVersion"])
        locked_paths = {entry["path"] for entry in self.lock["files"]}
        self.assertEqual(self.EXPECTED_LOCKED_PATHS, locked_paths)
        self.assertEqual(len(locked_paths), len(self.lock["files"]))
        for entry in self.lock["files"]:
            target = ROOT / entry["path"]
            self.assertTrue(target.is_file(), entry["path"])
            self.assertEqual(entry["sha256"], sha256(target), entry["path"])

    def test_snapshots_match_locked_unigram_shared_commit(self):
        shared = ROOT.parent / "nx-shared"
        self.assertTrue(
            shared.is_dir(),
            "nx-shared must be checked out next to nx-android for provenance tests",
        )
        commit = self.lock["source"]["commit"]
        self.assertRegex(commit, r"^[0-9a-f]{40}$")
        subprocess.run(
            ["git", "cat-file", "-e", commit + "^{commit}"],
            cwd=shared,
            check=True,
            capture_output=True,
        )
        for entry in self.lock["files"]:
            source = subprocess.run(
                [
                    "git",
                    "cat-file",
                    "blob",
                    commit + ":" + entry["sourcePath"],
                ],
                cwd=shared,
                check=True,
                capture_output=True,
            ).stdout
            if entry["sourcePath"].endswith(".java"):
                source = re.sub(rb"\bNx(?=[A-Z])", b"Unigram", source.replace(b"org.nx.", b"org.unigram."))
            self.assertEqual(source, (ROOT / entry["path"]).read_bytes().replace(b"\r\n", b"\n"))

    def test_generated_capability_ids_match_catalog(self):
        generated = dict(re.findall(
            r'public static final String ([A-Z0-9_]+) = "([^"]+)";',
            CAPABILITY_IDS.read_text(encoding="utf-8"),
        ))
        catalog = {
            item["symbol"]: item["id"]
            for item in self.catalog["capabilities"]
        }
        self.assertEqual(catalog, generated)

    def test_catalog_schema_snapshot_is_resolvable(self):
        schema_reference = self.catalog["$schema"]
        schema_path = (CONTRACTS / schema_reference).resolve()
        self.assertTrue(schema_path.is_file(), schema_reference)
        schema = load_json(schema_path)
        self.assertEqual(1, schema["properties"]["contractVersion"]["const"])
        self.assertEqual(
            ["Server", "Local", "Alternative", "Unavailable"],
            [
                item["const"]
                for item in schema["properties"]["resolutionStates"]["prefixItems"]
            ],
        )

    def test_java_strategy_map_matches_catalog(self):
        java_map = {}
        blocks = re.finditer(
            r"((?:\s*case UnigramCapabilityId\.[A-Z0-9_]+:\n)+)"
            r"\s*return Strategy\.([A-Z_]+);",
            self.resolver_source,
        )
        for block in blocks:
            symbols = re.findall(r"UnigramCapabilityId\.([A-Z0-9_]+)", block.group(1))
            for symbol in symbols:
                self.assertNotIn(symbol, java_map)
                java_map[symbol] = block.group(2)

        expected = {
            item["symbol"]: item["strategy"].upper()
            for item in self.catalog["capabilities"]
        }
        self.assertEqual(expected, java_map)

    def test_java_resolution_algorithm_is_canonical(self):
        self.assertEqual(self.EXPECTED_RESOLVER_SHA256, sha256(RESOLVER))
        source = " ".join(self.resolver_source.split())
        expected_fragments = (
            "Strategy strategy = strategyFor(capabilityId); "
            "if (strategy == null) { return UnigramCapabilityResolution.UNAVAILABLE; }",
            "case LOCAL: return localImplemented "
            "? UnigramCapabilityResolution.LOCAL : UnigramCapabilityResolution.UNAVAILABLE;",
            "case SERVER_ONLY: return "
            "isTelegramServerAuthorized(capabilityId, telegramServerEntitled) "
            "? UnigramCapabilityResolution.SERVER : UnigramCapabilityResolution.UNAVAILABLE;",
            "case SERVER_OR_LOCAL: if (isTelegramServerAuthorized("
            "capabilityId, telegramServerEntitled)) { "
            "return UnigramCapabilityResolution.SERVER; } return localImplemented "
            "? UnigramCapabilityResolution.LOCAL : UnigramCapabilityResolution.UNAVAILABLE;",
            "case SERVER_OR_ALTERNATIVE: if (isTelegramServerAuthorized("
            "capabilityId, telegramServerEntitled)) { "
            "return UnigramCapabilityResolution.SERVER; } return alternativeImplemented "
            "? UnigramCapabilityResolution.ALTERNATIVE "
            ": UnigramCapabilityResolution.UNAVAILABLE;",
            "if (!telegramServerEntitled) { return false; } "
            "Strategy strategy = strategyFor(capabilityId); "
            "return strategy == Strategy.SERVER_ONLY "
            "|| strategy == Strategy.SERVER_OR_LOCAL "
            "|| strategy == Strategy.SERVER_OR_ALTERNATIVE;",
        )
        for fragment in expected_fragments:
            self.assertIn(fragment, source)
        self.assertEqual(3, source.count("UnigramCapabilityResolution.SERVER"))
        self.assertEqual(4, source.count("isTelegramServerAuthorized("))

    def test_shared_golden_vectors(self):
        strategies = {
            item["id"]: item["strategy"]
            for item in self.catalog["capabilities"]
        }
        self.assertEqual(self.catalog["contractVersion"], self.vectors["contractVersion"])
        for case in self.vectors["cases"]:
            actual = reference_resolve(
                strategies.get(case["capabilityId"]),
                case["serverEntitled"],
                case["localImplemented"],
                case["alternativeImplemented"],
            )
            self.assertEqual(case["expected"], actual, case["name"])

    def test_resolution_invariants_for_every_boolean_combination(self):
        for capability in self.catalog["capabilities"]:
            strategy = capability["strategy"]
            for server, local, alternative in itertools.product((False, True), repeat=3):
                result = reference_resolve(strategy, server, local, alternative)
                if result == "Server":
                    self.assertTrue(server, capability["id"])
                    self.assertNotEqual("local", strategy, capability["id"])
                if strategy == "local":
                    self.assertEqual(
                        "Local" if local else "Unavailable",
                        result,
                        capability["id"],
                    )

    def test_every_java_server_result_uses_entitlement_boundary(self):
        source = self.resolver_source
        self.assertIn("if (!telegramServerEntitled)", source)
        occurrences = list(re.finditer(r"UnigramCapabilityResolution\.SERVER", source))
        self.assertGreater(len(occurrences), 0)
        for occurrence in occurrences:
            preceding = source[max(0, occurrence.start() - 220):occurrence.start()]
            self.assertIn("isTelegramServerAuthorized", preceding)

    def test_contract_lock_is_listed_in_feature_manifest(self):
        manifest = (ROOT / ".fork/features/unigram-foundation.yml").read_text(
            encoding="utf-8"
        )
        owned_block = re.search(
            r"(?m)^owned_paths:\n((?:  - [^\n]+\n)+)", manifest
        ).group(1)
        owned_paths = {
            line.removeprefix("  - ")
            for line in owned_block.splitlines()
            if line.startswith("  - ")
        }
        expected_owned_paths = self.EXPECTED_LOCKED_PATHS | {
            ".fork/README.md",
            ".fork/contracts.lock.json",
            ".fork/tests/test_unigram_foundation.py",
            "TMessagesProj/src/main/java/org/unigram/android/features/UnigramFeatureResolver.java",
        }
        self.assertEqual(expected_owned_paths, owned_paths)
        self.assertIn("repository: nx-shared", manifest)
        self.assertIn("commit: " + self.lock["source"]["commit"], manifest)

        unigram_source_files = {
            path.relative_to(ROOT).as_posix()
            for path in (JAVA_ROOT / "org/unigram").rglob("*")
            if path.is_file()
        }
        expected_source_files = {
            path
            for path in expected_owned_paths
            if path.startswith("TMessagesProj/src/main/java/org/unigram/")
        }
        self.assertTrue(expected_source_files <= unigram_source_files)

    def test_optional_telemetry_contract_defaults_to_deny(self):
        source = TELEMETRY_CATEGORY.read_text(encoding="utf-8")
        self.assertIn("DEFAULT_ALLOWED = false", source)
        self.assertIn("UNKNOWN_CATEGORY_ALLOWED = false", source)


class ForkMetadataTests(unittest.TestCase):
    def test_upstream_baseline_is_exact(self):
        upstream = load_json(ROOT / ".fork/upstream.json")
        self.assertEqual("android", upstream["platform"])
        self.assertEqual(
            "https://github.com/DrKLO/Telegram.git",
            upstream["canonical_url"],
        )
        self.assertEqual(
            "6121048fa20114a8a44534ffad0758a5587be63d",
            upstream["integrated"]["commit"],
        )
        self.assertEqual("13.5.0", upstream["integrated"]["version"])
        self.assertEqual(7494, upstream["integrated"]["version_code"])

    def test_namespace_is_explicitly_branded(self):
        feature = (ROOT / ".fork/features/unigram-foundation.yml").read_text(
            encoding="utf-8"
        )
        readme = (ROOT / ".fork/README.md").read_text(encoding="utf-8")
        self.assertIn("value: org.unigram", feature)
        self.assertIn("status: permanent", feature)
        self.assertIn("decision: D-001", feature)
        self.assertIn("`org.unigram` Java namespace is permanent", readme)
        properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
        application_id = re.search(r"(?m)^APP_PACKAGE=(.+)$", properties).group(1)
        self.assertIn("`" + application_id + "`", readme)

    def test_login_errors_cover_initial_and_repeated_code_requests(self):
        alerts = (ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Components/AlertsCreator.java").read_text()
        self.assertIn("request instanceof TLMethod_auth_sendCode || request instanceof TLMethod_auth_resendCode", alerts)

    def test_every_upstream_owned_touch_is_registered(self):
        hooks = (ROOT / ".fork/hooks.yml").read_text(encoding="utf-8")
        registered_paths = set(re.findall(r"(?m)^    path: (.+)$", hooks))
        self.assertTrue(registered_paths)

        baseline = load_json(ROOT / ".fork/upstream.json")["integrated"]["commit"]
        # Compare the worktree to upstream even while a vendored directory is becoming a submodule.
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, GIT_INDEX_FILE=str(Path(tmp) / "baseline.index"))

            def baseline_git(*args):
                return subprocess.run(
                    ["git", *args], cwd=ROOT, env=env, check=True, capture_output=True, text=True,
                ).stdout.splitlines()

            baseline_git("read-tree", baseline)
            changed = baseline_git("diff", "--name-only", baseline)
            untracked = baseline_git("ls-files", "--others", "--exclude-standard")

        declared_owned = set()
        for feature in (ROOT / ".fork/features").glob("*.yml"):
            section = re.search(r"(?m)^owned_paths:\n((?:  - [^\n]+\n)+)", feature.read_text())
            if section:
                declared_owned.update(line.removeprefix("  - ") for line in section.group(1).splitlines())
        upstream_paths = set(subprocess.run(
            ["git", "ls-tree", "-r", "--name-only", baseline],
            cwd=ROOT, check=True, capture_output=True, text=True,
        ).stdout.splitlines())

        changed_paths = set(changed + untracked)
        for path in tuple(changed_paths):
            if not (ROOT / path).is_dir():
                continue
            entry = subprocess.run(
                ["git", "ls-tree", baseline, "--", path],
                cwd=ROOT, check=True, capture_output=True, text=True,
            ).stdout
            if not entry.startswith("160000 commit "):
                continue
            submodule_baseline = entry.split()[2]
            submodule_changed = subprocess.run(
                ["git", "diff", "--name-only", submodule_baseline],
                cwd=ROOT / path, check=True, capture_output=True, text=True,
            ).stdout.splitlines()
            submodule_untracked = subprocess.run(
                ["git", "ls-files", "--others", "--exclude-standard"],
                cwd=ROOT / path, check=True, capture_output=True, text=True,
            ).stdout.splitlines()
            changed_paths.remove(path)
            changed_paths.update(
                path + "/" + name
                for name in submodule_changed + submodule_untracked
            )

        for path in changed_paths:
            if path in declared_owned and path not in upstream_paths:
                continue
            if path.startswith(".fork/") or path.startswith(
                    "TMessagesProj/src/main/java/org/unigram/"):
                continue
            self.assertIn(path, registered_paths, "unregistered upstream-owned path")


if __name__ == "__main__":
    unittest.main()
