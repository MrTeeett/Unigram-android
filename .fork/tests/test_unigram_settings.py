#!/usr/bin/env python3

import json
from pathlib import Path
import re
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
UNIGRAM_SETTINGS = JAVA / "org/unigram/android/settings/UnigramSettingsActivity.java"
TELEGRAM_SETTINGS = JAVA / "org/telegram/ui/SettingsActivity.java"
HOOKS = ROOT / ".fork/hooks.yml"
FEATURE = ROOT / ".fork/features/unigram-settings.yml"
UPSTREAM = ROOT / ".fork/upstream.json"

UNIGRAM_IMPORT = "import org.unigram.android.settings.UnigramSettingsActivity;"
UNIGRAM_ENTRY = "UnigramSettingsActivity.addMainEntry(items, this);"


def read(path):
    return path.read_text(encoding="utf-8")


def upstream_baseline():
    return json.loads(read(UPSTREAM))["integrated"]["commit"]


def git(*arguments):
    return subprocess.run(
        ["git", *arguments],
        cwd=ROOT,
        check=True,
        capture_output=True,
        text=True,
    ).stdout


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


def hook_block(source, hook_id):
    blocks = re.split(r"(?m)^  - id: ", source)[1:]
    for block in blocks:
        if block.splitlines()[0] == hook_id:
            return block
    raise AssertionError("unregistered hook: " + hook_id)


class UnigramSettingsUiTests(unittest.TestCase):
    def test_entry_is_one_isolated_upstream_call(self):
        current = read(TELEGRAM_SETTINGS)
        baseline = git("show", upstream_baseline() + ":" + TELEGRAM_SETTINGS.relative_to(ROOT).as_posix())

        self.assertNotIn(UNIGRAM_IMPORT, baseline)
        self.assertNotIn(UNIGRAM_ENTRY, baseline)
        self.assertEqual(1, current.count(UNIGRAM_IMPORT))
        self.assertEqual(1, current.count(UNIGRAM_ENTRY))

        diff = git(
            "diff",
            "--unified=0",
            upstream_baseline(),
            "--",
            TELEGRAM_SETTINGS.relative_to(ROOT).as_posix(),
        )
        added = [
            line[1:]
            for line in diff.splitlines()
            if line.startswith("+") and not line.startswith("+++")
        ]
        self.assertEqual(1, sum(UNIGRAM_IMPORT in line for line in added))
        self.assertEqual(1, sum(UNIGRAM_ENTRY in line for line in added))

        entry_position = current.index(UNIGRAM_ENTRY)
        self.assertLess(current.index("private void fillItems("), entry_position)
        self.assertLess(entry_position, current.index("private void onClick("))

    def test_entry_is_a_separate_card_immediately_below_the_profile(self):
        main = read(TELEGRAM_SETTINGS)
        self.assertRegex(main, r"items.add\(UItem.asCustomShadow\(topView, 200 - 12\)\);\s*"
                              r"UnigramSettingsActivity.addMainEntry\(items, this\);")
        self.assertLess(main.index(UNIGRAM_ENTRY), main.index("R.string.SettingsAccount)"))
        nx = read(UNIGRAM_SETTINGS)
        self.assertIn("R.string.UnigramSettings", nx)
        self.assertIn("R.drawable.unigram_settings, settingsTitle()", nx)
        self.assertIn("SettingCell cell = new SettingCell(", nx)
        self.assertIn("IconBackgroundColors.PURPLE", nx)
        self.assertRegex(nx, r"items.add\(UItem.asCustom\(cell\)\);\s*"
                            r"items.add\(UItem.asShadow\(null\)\);")

    def test_page_has_no_fake_controls_or_egress(self):
        source = read(UNIGRAM_SETTINGS)
        for forbidden in (
            "SharedPreferences",
            "ConnectionsManager",
            "sendRequest(",
            "asSwitch(",
            "setChecked(",
            "putBoolean(",
            "http://",
            "https://",
        ):
            self.assertNotIn(forbidden, source)

        self.assertIn("UnigramGeneralSettingsCell", source)
        self.assertIn("parent.presentFragment(", source)
        self.assertEqual(1, source.count("new UnigramSettingsActivity()"))


class UnigramSettingsMetadataTests(unittest.TestCase):
    def test_feature_manifest_owns_code_and_declares_no_endpoint(self):
        feature = read(FEATURE)
        owned = yaml_list(feature, "owned_paths")
        integrated = yaml_list(feature, "integration_paths")
        hooks = yaml_list(feature, "hooks")

        self.assertEqual(
            {
                ".fork/features/unigram-settings.yml",
                ".fork/tests/test_unigram_settings.py",
                ".fork/tests/check_settings_localization.py",
                "TMessagesProj/src/main/res/values/unigram_settings.xml",
                "TMessagesProj/src/main/res/values-ru/unigram_settings.xml",
                UNIGRAM_SETTINGS.relative_to(ROOT).as_posix(),
                "TMessagesProj/src/main/java/org/unigram/android/settings/UnigramSettingsFragment.java",
                "TMessagesProj/src/main/java/org/unigram/android/settings/UnigramSettingsSearch.java",
            },
            set(owned),
        )
        self.assertEqual(
            [TELEGRAM_SETTINGS.relative_to(ROOT).as_posix()],
            integrated,
        )
        self.assertEqual(["unigram-settings-main-entry"], hooks)
        self.assertIn("external_endpoints: []", feature)
        self.assertIn("feature: unigram-foundation", feature)
        self.assertIn("F-UI-001", feature)
        self.assertIn("id: unigram-settings-runtime-smoke", feature)

    def test_registered_hook_has_a_feature_local_budget(self):
        block = hook_block(read(HOOKS), "unigram-settings-main-entry")
        self.assertIn(
            "path: " + TELEGRAM_SETTINGS.relative_to(ROOT).as_posix(),
            block,
        )
        self.assertIn("- unigram-settings", block)
        self.assertIn("anchor: UnigramSettingsActivity.addMainEntry", block)
        self.assertIn("- general-settings", block)
        self.assertEqual(1, read(HOOKS).count("    path: " + TELEGRAM_SETTINGS.relative_to(ROOT).as_posix() + "\n"))
        diff = git("diff", "--unified=0", "--diff-algorithm=myers", upstream_baseline(),
                   "--", TELEGRAM_SETTINGS.relative_to(ROOT).as_posix())
        max_hunks = int(re.search(r"(?m)^      max_hunks: (\d+)$", block).group(1))
        max_added = int(re.search(r"(?m)^      max_added_lines: (\d+)$", block).group(1))
        self.assertLessEqual(len(re.findall(r"(?m)^@@ ", diff)), max_hunks)
        self.assertLessEqual(sum(line.startswith("+") and not line.startswith("+++")
                                 for line in diff.splitlines()), max_added)
        self.assertIn("- unigram-settings-static-regression", block)
        self.assertIn("- unigram-settings-runtime-smoke", block)

    def test_feature_specific_markers_fit_budget_independently(self):
        """Future registered hooks may share SettingsActivity without breaking this test."""
        diff = git(
            "diff",
            "--unified=0",
            upstream_baseline(),
            "--",
            TELEGRAM_SETTINGS.relative_to(ROOT).as_posix(),
        )
        feature_lines = [
            line
            for line in diff.splitlines()
            if line.startswith("+")
            and not line.startswith("+++")
            and (UNIGRAM_IMPORT in line or UNIGRAM_ENTRY in line)
        ]
        feature_hunks = set()
        current_hunk = None
        for line in diff.splitlines():
            if line.startswith("@@ "):
                current_hunk = line
            elif line in feature_lines:
                feature_hunks.add(current_hunk)

        block = hook_block(read(HOOKS), "unigram-settings-main-entry")
        max_hunks = int(re.search(r"(?m)^      max_hunks: (\d+)$", block).group(1))
        max_added = int(
            re.search(r"(?m)^      max_added_lines: (\d+)$", block).group(1)
        )
        self.assertEqual(2, len(feature_lines))
        self.assertLessEqual(len(feature_hunks), max_hunks)
        self.assertLessEqual(len(feature_lines), max_added)


if __name__ == "__main__":
    unittest.main()
