import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
SETTINGS = JAVA / "org/unigram/android/settings"


class GeneralSettingsTests(unittest.TestCase):
    def test_huawei_build_only_uses_its_own_registration(self):
        module = ROOT / "TMessagesProj_AppHuawei"
        build = (module / "build.gradle").read_text()
        self.assertIn("it.package_name == APP_PACKAGE", build)
        self.assertIn("agc?.client?.package_name == APP_PACKAGE", build)
        self.assertLess(build.index("if (hmsId)"), build.index("apply plugin: 'com.huawei.agconnect'"))
        self.assertIn("appid=${hmsAppId}", (module / "src/main/AndroidManifest.xml").read_text())

    def test_unifiedpush_toolchain_supports_published_kotlin_metadata(self):
        build = (ROOT / "build.gradle").read_text()
        build_src = (ROOT / "buildSrc/build.gradle.kts").read_text()
        wrapper = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
        library = (ROOT / "TMessagesProj/build.gradle").read_text()

        def version(pattern, source):
            return tuple(map(int, re.search(pattern, source).group(1).split(".")))

        # AGP 9 supplies the Android Kotlin compiler. buildSrc uses Gradle's bundled Kotlin DSL.
        self.assertIn("org.unifiedpush.android:connector:3.3.3", library)
        agp = version(r"com.android.tools.build:gradle:([\d.]+)", build)
        self.assertGreaterEqual(agp, (9, 5, 2))
        self.assertEqual(agp, version(r"com.android.tools.build:gradle:([\d.]+)", build_src))
        self.assertIn("`kotlin-dsl`", build_src)
        self.assertNotIn("org.jetbrains.kotlin.android", (ROOT / ".fork/gradle/translation.gradle").read_text())
        self.assertGreaterEqual(version(r"gradle-([\d.]+)-bin", wrapper), (9, 9))
        self.assertRegex(
            library,
            r"recaptcha:18\.7\.1'[\s\S]+exclude group: 'androidx\.security', module: 'security-crypto'",
        )
        connections = (JAVA / "org/telegram/tgnet/ConnectionsManager.java").read_text()
        self.assertRegex(
            connections,
            r"public boolean getForceTryIPv6\(\) \{\s*return forceTryIpV6;\s*\}",
        )
        manifest = (ROOT / "TMessagesProj/src/main/AndroidManifest.xml").read_text()
        self.assertNotIn("FirebaseInitProvider", manifest)

    def test_generated_availability_and_ui_agree(self):
        source = (SETTINGS / "UnigramGeneralCatalog.java").read_text()
        literal = re.search(r"static final String JSON = (.*);", source).group(1)
        catalog = json.loads(json.loads(literal))
        rows = [row for group in catalog["groups"] for row in group["settings"]]
        self.assertEqual(54, len([r for r in rows if not r.get("dependent")]))
        self.assertTrue(all("android" in r["implemented"] for r in rows))
        self.assertEqual([False], [r["default"] for r in rows if r["key"] == "HideNewsFeed"])
        self.assertIn('UnigramGeneralSettings.bool("HideNewsFeed")', (JAVA / "org/telegram/messenger/MessagesController.java").read_text())
        activity = (SETTINGS / "UnigramGeneralSettingsActivity.java").read_text()
        self.assertIn("!UnigramGeneralSettings.available(key)", activity)
        self.assertIn("false, false, false", activity)
        self.assertIn("Пока не перенесено", activity)
        self.assertIn("!available(key)", (SETTINGS / "UnigramGeneralSettings.java").read_text())

    def test_general_rows_wrap_titles_and_preserve_donor_descriptions(self):
        cell = (SETTINGS / "UnigramGeneralSettingsCell.java").read_text()
        activity = (SETTINGS / "UnigramGeneralSettingsActivity.java").read_text()
        catalog_source = (SETTINGS / "UnigramGeneralCatalog.java").read_text()
        literal = re.search(r"static final String JSON = (.*);", catalog_source).group(1)
        catalog = json.loads(json.loads(literal))
        rows = {row["key"]: row for group in catalog["groups"] for row in group["settings"]}
        self.assertIn("titleView.setSingleLine(false)", cell)
        self.assertIn("titleView.getMeasuredHeight()", cell)
        self.assertIn("MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.AT_MOST)", cell)
        self.assertNotIn("contentWidth * 2 / 5", cell)
        self.assertIn('row.optJSONObject("description")', activity)
        self.assertIn('key.equals("customSavePath")', activity)
        self.assertEqual("4.8K -> 4777", rows["DisableNumberRounding"]["description"]["ru"])
        self.assertIn("Подарки", rows["PreferCommonGroupsTab"]["description"]["ru"])
        self.assertIn("Долгое нажатие", rows["HideAllTab"]["description"]["ru"])

    def test_preferences_are_local_validated_and_do_not_clear_other_values(self):
        settings = (SETTINGS / "UnigramGeneralSettings.java").read_text()
        self.assertIn('"nx-general-v1", Context.MODE_PRIVATE', settings)
        self.assertIn("ClassCastException", settings)
        self.assertIn("value >= 0 && value <", settings)
        self.assertIn("text.length() > 1024", settings)
        self.assertNotIn(".clear()", settings)

    def test_custom_title_reaches_both_chat_list_headers_and_refreshes(self):
        dialogs = (JAVA / "org/telegram/ui/DialogsActivity.java").read_text()
        self.assertNotIn("telegram_logo_2", dialogs)
        self.assertIn('UnigramGeneralHooks.dialogTitle(currentAccount, null, "Unigram")', dialogs)
        self.assertIn("dialogStoriesCell.setDialogTitle(title)", dialogs)
        self.assertGreaterEqual(dialogs.count("updateUnigramDialogTitle();"), 4)
        refresh = dialogs.split("private void updateUnigramDialogTitle() {", 1)[1].split("\n    }", 1)[0]
        for guard in ("onlySelect", "folderId != 0", "communityId != 0", "actionBar == null",
                      "actionBar.isActionModeShowed(null)"):
            self.assertIn(guard, refresh)
        self.assertIn('UnigramGeneralHooks.dialogTitle(currentAccount, folder, "Unigram")', refresh)
        hooks = (SETTINGS / "UnigramGeneralHooks.java").read_text()
        self.assertLess(hooks.index('"FolderNameAsTitle"'), hooks.index('"CustomTitleUserName"'))
        self.assertLess(hooks.index('"CustomTitleUserName"'), hooks.index('textForDisplay("CustomTitle")'))

    def test_stories_title_preserves_upload_and_connection_overlays_and_emoji_status(self):
        stories = (JAVA / "org/telegram/ui/Stories/DialogStoriesCell.java").read_text()
        self.assertIn("public void setDialogTitle(CharSequence title)", stories)
        self.assertRegex(stories, r"if \(TextUtils.isEmpty\(currentTitle\)\) \{\s*currentTitle = dialogTitle;")
        self.assertIn("!hasOverlayText && !TextUtils.isEmpty(dialogTitle)", stories)
        self.assertIn("currentTitle = uploadingString", stories)
        self.assertIn("titleView.setText(textToSet", stories)
        self.assertEqual(3, stories.count("setValue(!TextUtils.isEmpty(currentTitle) || hasOverlayText,"))
        self.assertIn("isDialogTitle() ? titleAlpha : logoAlpha", stories)
        self.assertIn("Math.min(titleView.width(), Math.max(0,", stories)

    def test_sticker_shortcut_stays_inside_unigram_settings(self):
        main = (JAVA / "org/telegram/ui/SettingsActivity.java").read_text()
        nx = (SETTINGS / "UnigramSettingsActivity.java").read_text()
        self.assertNotIn("ShowStickersRowToplevel", main)
        self.assertNotIn("new StickersActivity", main)
        self.assertIn('UnigramGeneralSettings.bool("ShowStickersRowToplevel")', nx)
        self.assertIn("SettingCell.Factory.of(STICKER_SETTINGS", nx)
        self.assertIn("new StickersActivity(MediaDataController.TYPE_IMAGE, null)", nx)

    def test_download_guards_only_wrap_automatic_policy(self):
        source = (JAVA / "org/telegram/messenger/DownloadController.java").read_text()
        self.assertEqual(4, source.count("UnigramGeneralHooks.blockAutomaticDownload("))
        loader = (JAVA / "org/telegram/messenger/FileLoader.java").read_text()
        self.assertNotIn("UnigramGeneralFilePolicy", loader)
        self.assertNotIn("blockAutomaticDownload", loader)

    def test_folder_counter_setting_does_not_hide_individual_chat_badges(self):
        cell = (JAVA / "org/telegram/ui/Cells/DialogCell.java").read_text()
        self.assertNotIn('"IgnoreUnreadCount"', cell)
        storage = (JAVA / "org/telegram/messenger/MessagesStorage.java").read_text()
        self.assertEqual(2, storage.count('UnigramGeneralSettings.integer("IgnoreUnreadCount") == 1'))
        self.assertEqual(3, storage.count("if (unigramIgnoreMuted && mutedDialogs.indexOfKey(did) >= 0) continue;"))
        activity = (JAVA / "org/telegram/ui/DialogsActivity.java").read_text()
        self.assertIn('UnigramGeneralSettings.integerForDisplay("IgnoreUnreadCount") == 2', activity)

    def test_styles_restore_custom_width_and_navigation_has_a_recovery_entry(self):
        slider = (JAVA / "org/telegram/ui/Components/SeekBarView.java").read_text()
        self.assertIn("lineWidthDp = customLineWidthDp", slider)
        dialogs = (JAVA / "org/telegram/ui/DialogsActivity.java").read_text()
        self.assertIn("-1001, R.drawable.msg_settings", dialogs)

    def test_port_uses_current_telegram_java_apis(self):
        avatar = (JAVA / "org/telegram/ui/Components/ChatAvatarContainer.java").read_text()
        self.assertNotIn("LastSeenHelper", avatar)
        self.assertNotIn("setChatInfoChannelMsg", avatar)
        photo = (JAVA / "org/telegram/ui/PhotoViewer.java").read_text()
        self.assertNotIn("setSubItemVisibility", photo)
        self.assertIn("setSubItemShown", photo)
        application = (JAVA / "org/telegram/messenger/ApplicationLoader.java").read_text()
        self.assertIn('setUserAgentValue("Unigram " + BuildVars.BUILD_VERSION_STRING)', application)
        for relative in (
            "org/telegram/messenger/GoogleLocationProvider.java",
            "org/telegram/ui/LaunchActivity.java",
            "org/telegram/ui/PassportActivity.java",
        ):
            self.assertNotIn(
                "PushListenerController.GooglePushListenerServiceProvider",
                (JAVA / relative).read_text(),
            )

    def test_unified_push_keeps_each_message_alive_until_processing_finishes(self):
        controller = (JAVA / "org/telegram/messenger/PushListenerController.java").read_text()
        method = controller.split("public static void processRemoteMessage", 1)[1]
        method = method.split("private static void onDecryptError", 1)[0]
        self.assertIn('pushType == PUSH_TYPE_HUAWEI ? "HCM" : "UP"', method)
        self.assertIn("CountDownLatch countDownLatch = new CountDownLatch(1);", method)
        self.assertNotIn("private static CountDownLatch countDownLatch", controller)
        self.assertIn("private static void onDecryptError(CountDownLatch countDownLatch)", controller)

    def test_general_settings_animate_boolean_switch_before_refreshing_rows(self):
        activity = (JAVA / "org/unigram/android/settings/UnigramGeneralSettingsActivity.java").read_text()
        toggle = activity.split('if (row.optString("type").equals("boolean")) {', 1)[1]
        toggle = toggle.split('} else if (row.optString("type").equals("choice")) {', 1)[0]
        self.assertIn("((UnigramGeneralSettingsCell) view).setChecked(checked);", toggle)
        self.assertLess(toggle.index("setChecked(checked)"), toggle.index("save(key, checked)"))

    def test_contact_sorting_and_section_letters_use_the_display_name_order(self):
        contacts = (JAVA / "org/telegram/messenger/ContactsController.java").read_text()
        self.assertNotIn("UserObject.getFirstName", contacts)
        self.assertEqual(2, contacts.count("String key = formatName(user);"))
        self.assertIn("String name = formatName(first_name, last_name)", contacts)
        locale = (JAVA / "org/telegram/messenger/LocaleController.java").read_text()
        self.assertIn('nameDisplayOrder = org.unigram.android.settings.UnigramGeneralSettings.integer("NameOrder")', locale)


if __name__ == "__main__":
    unittest.main()
