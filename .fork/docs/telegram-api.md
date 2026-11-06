# Telegram API credentials for Android builds

Obtain your application's `api_id` and `api_hash` through
[Telegram API development tools](https://my.telegram.org/apps). The build has
no default API credentials. All variants require a complete valid pair during
Gradle configuration, including Android Studio sync.

## Supply credentials at build time

In Bash, read values interactively so the values are not part of shell history
or command-line arguments. Disable shell tracing first:

```bash
set +x
read -r -p 'Telegram api_id: ' TELEGRAM_APP_ID
read -r -s -p 'Telegram api_hash: ' TELEGRAM_APP_HASH
printf '\n'
export TELEGRAM_APP_ID TELEGRAM_APP_HASH
```

Then start the required Gradle task in your build environment. The process
that launches Gradle must inherit both variables. For CI, configure these
names as secrets injected into the build process environment. When done:

```bash
unset TELEGRAM_APP_ID TELEGRAM_APP_HASH
```

Every build or compiling check must run inside a verified OS-level limit of
at most 4 GiB for the whole process tree, with one worker/native job. Configure
Gradle conservatively too (`--no-daemon --no-parallel --max-workers=1`,
`-Dorg.gradle.jvmargs='-Xmx2g -XX:MaxMetaspaceSize=512m'`,
`-Pkotlin.compiler.execution.strategy=in-process`, `CMAKE_BUILD_PARALLEL_LEVEL=1`).
These tool options alone do not enforce the required total memory limit.

## Local file alternative

Add the following names with your own values to `nx-android/local.properties`
(preserve any existing `sdk.dir` and other settings):

```properties
TELEGRAM_APP_ID=<your api_id>
TELEGRAM_APP_HASH=<your api_hash>
```

Use actual values without quotes or angle brackets. This file is already
ignored by Git. On Linux, restrict its permissions with `chmod 600 local.properties`.
Do not put the values in the tracked `gradle.properties` or `BuildVars.java`.

If either environment variable is present, both credentials must come from
the environment; the local file is ignored for this pair. An incomplete or
empty environment pair fails instead of silently mixing two applications'
credentials. Otherwise both values come from `local.properties`.

The API ID must be a positive 32-bit integer and the hash must contain exactly
32 hexadecimal characters. Validation errors do not include the supplied
values. A valid format does not prove that Telegram accepts the credentials.

## Visibility

This keeps credentials out of tracked source files and avoids typing them
into shell commands. Gradle generates `BuildConfig` with the values, which
are also embedded in the APK and can be extracted. Environment injection
does not hide credentials from someone who can inspect the build process.
Treat generated sources, build caches and APKs accordingly; do not publish
environment dumps or verbose diagnostics containing secrets.

## Login stays on the phone screen after confirmation

A server rejection of `auth.sendCode` must display an error dialog. The initial
code request and resend request share the existing error handler, including a
fallback that shows unknown server errors. This adds no automatic retry.

`API_ID_PUBLISHED_FLOOD` means Telegram currently refuses that application API
ID; `API_ID_INVALID` means the API ID is invalid. These are application
credential errors. Obtain your own pair and rebuild with both values supplied
as described above. See the official [auth.sendCode error list](https://core.telegram.org/method/auth.sendCode)
and [application registration guide](https://core.telegram.org/api/obtaining_api_id).

Check the script that actually launches Gradle: a hard-coded environment pair
in a `.cmd`, shell script or IDE run configuration overrides `local.properties`.
Do not substitute another published or sample pair. Restart or reinstall of the
same APK cannot replace its embedded credentials. Format validation during
configuration does not test server acceptance.
