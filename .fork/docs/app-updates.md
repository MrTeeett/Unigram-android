# Updating Unigram Android

Open **Unigram Settings → Unigram updates**. Stable releases and automatic checks are enabled initially. Enable **Development builds (dev)** on each device that should follow the dev branch. **Update** checks immediately on either channel even when automatic checks are off. Both channels require a strictly higher APK version code.

Unigram checks when the app returns to the foreground or is unlocked, at most once every six hours per channel unless you check manually. A failed manual check reports an error. Automatic failures are silent. No alarm or periodic background service is installed. Downloading requires your confirmation. Android may also ask to allow installation from Unigram and to confirm the package.

## Automatic dev builds

A successful Android workflow on `main` publishes the universal APK, four ABI-specific APKs and their checksums to the [dev prerelease](https://github.com/MrTeeett/Unigram-android/releases/tag/dev). These test builds use the public test certificate. Anyone with the public test key can sign a replacement APK. Use a private key for production.

The workflow adds its run number to `APP_VERSION_CODE` before Gradle applies the flavor digit. Use a larger code for the next stable release. The generated `dev` branch and tag point to the same snapshot with `updates/org.unigram.messenger.json`. The app downloads the universal APK. Verification branches only build and check packages.

## Publish a production build

1. Use a public repository and your **own private release signing key**. Keep the application ID and signing certificate unchanged across channels. A build installed with a different certificate cannot be updated in place. Never distribute a build signed with a bundled or debug keystore.
2. Build a universal APK with an increasing Gradle property such as **-PAPP_VERSION_CODE=7495** on the afat variant. The Android Gradle plugin adds a flavor digit. Use one increasing sequence for both channels. A version name alone cannot distinguish consecutive builds.
3. Put the Android SDK build-tools directory containing aapt and apksigner on PATH. From the repository root, run one of these commands with the actual signed APK.

~~~sh
python3 .fork/tools/package_update.py dist/Unigram-74959.apk --channel stable
python3 .fork/tools/package_update.py dist/Unigram-74969.apk --channel dev
~~~

The tool verifies the APK with apksigner, reads its installed package ID, version name and version code, and writes `<applicationId>.json` next to it. For the main package the name is **org.unigram.messenger.json**. Keep separate files for variants such as **org.unigram.messenger.web**.

| Channel | Where to publish the JSON | Where to publish the APK |
| --- | --- | --- |
| Stable | Attach to the [latest public release](https://docs.github.com/en/repositories/releasing-projects-on-github/linking-to-releases) in MrTeeett/Unigram-android | Attach to the same release |
| Dev | Commit under **updates/** on branch **dev** | Attach to the prerelease tagged **dev** |
| Dev with **--storage branch** | Commit under **updates/** on branch **dev** | Commit alongside the JSON if it fits [GitHub file limits](https://docs.github.com/en/repositories/working-with-files/managing-large-files/about-large-files-on-github) |

Use unique asset filenames per build. Upload the APK before publishing its JSON. Keep the rolling dev prerelease separate from the latest stable release. The clients read public files without credentials. A private repository or missing JSON will make a check fail. The tool only prepares local files.

Before opening the installer, Unigram verifies the size, SHA-256, application ID, version and exact signing certificates. The cached APK can be used again after a cancelled installation and is removed after a successful upgrade. Verify that cancelling a download stops progress, a lower build is ignored, and changing channels does not offer a downgrade.

## Feed tests

Run with a JDK 17 toolchain and set GSON_JAR to the existing Gson dependency.

~~~sh
out=$(mktemp -d)
javac -cp "$GSON_JAR" -d "$out" TMessagesProj/src/main/java/org/unigram/android/updates/UpdateFeed.java .fork/tests/UpdateFeedTest.java
java -ea -cp "$GSON_JAR:$out" org.unigram.android.updates.UpdateFeedTest
~~~
