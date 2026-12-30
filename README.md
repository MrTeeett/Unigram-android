<p align="center">
  <img src=".fork/branding/app.svg" width="112" height="112" alt="Unigram">
</p>
<h1 align="center">Unigram Android</h1>
<p align="center">An unofficial Telegram client for Android with translation, on-device transcription, and settings sync.</p>
<p align="center">
  <a href="https://github.com/MrTeeett/Unigram-android/releases">Releases</a> ·
  <a href="https://github.com/MrTeeett/Unigram-android/issues">Feedback</a> ·
  <a href="https://github.com/MrTeeett/Unigram-desktop">Desktop</a>
</p>

Unigram is in development. Published APKs will appear on the Releases page.

## Features

- [Check for updates](.fork/docs/app-updates.md) automatically or on demand and choose stable releases or the dev branch in Unigram settings.
- Choose a translation service or configure an AI translation provider.
- [Transcribe voice messages on the device](.fork/docs/local-transcription.md) with Telegram TinyASR, Whisper or Parakeet.
- Hide the news feed under Unigram Settings → General → Hide news feed. You can still open individual channels.
- [Pair devices with a QR code](.fork/docs/settings-sync.md) and sync selected settings between Android and Desktop using your own server.
- [Use an embedded Xray proxy](.fork/docs/xray-proxy.md) for Telegram connections.
- Choose between the Sky, Peach, and Twilight Unigram launcher icons.

## Build from source

```sh
git clone --recurse-submodules https://github.com/MrTeeett/Unigram-android.git
cd Unigram-android
```

1. Open the repository in Android Studio and install Android SDK 36 and NDK `27.2.12479018`.
2. Supply your own Telegram `api_id` and `api_hash` through the environment or the ignored `local.properties`. See the [API credentials guide](.fork/docs/telegram-api.md).
3. Run `./gradlew :TMessagesProj_App:assembleAfatDebug` to build a test APK. On Windows, use `gradlew.bat`.

Use your own Android signing key for distribution. Firebase push requires a Firebase configuration for the Unigram application ID, `org.unigram.messenger`, or the variant you build.

## Upstream and license

Based on [Telegram for Android](https://github.com/DrKLO/Telegram). See the [license](LICENSE), [Telegram API](https://core.telegram.org/api), and [MTProto documentation](https://core.telegram.org/mtproto).
