# Android dev builds

The Unigram Android dev workflow runs on pushes to `main` and `test`. It builds
the Release variant with a universal APK plus separate APKs for ARM64, ARM,
x86-64 and x86. Each APK includes its native libraries. The universal APK works
on all four architectures. The workflow checks the package ID, certificate,
native payload and the English and Russian localization before publishing.

`main` updates the `dev` prerelease and `test` updates `dev-test`. Each release
links its source commit and checksums. The workflow needs the repository secrets
`TELEGRAM_APP_ID` and `TELEGRAM_APP_HASH`.

The `test` branch can use the signing certificate in the repository. To publish
from `main`, add a persistent release keystore using
`UNIGRAM_ANDROID_KEYSTORE_B64`, `UNIGRAM_ANDROID_STORE_PASSWORD`,
`UNIGRAM_ANDROID_KEY_ALIAS` and `UNIGRAM_ANDROID_KEY_PASSWORD`. Android requires
the same certificate for upgrades. Switching from the test certificate requires
a one-time reinstall.
