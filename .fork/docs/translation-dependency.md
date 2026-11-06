# Nagram translator dependency

The donor snapshot pins `app.nekogram.translator:translator:1.6.1`. Its AAR
metadata requires compileSdk 37; the integrated official Telegram client uses
36. The Unigram Gradle adapter consumes the archive's **unchanged `classes.jar`**
and its consumer ProGuard rules. It does not edit the AAR metadata or raise the
client's compileSdk/targetSdk, and checks both archive and JAR SHA-256 values
before extraction.

The pinned archive contains only `classes.jar`, an empty resource index, a
package manifest, consumer rules, and AAR metadata. There are no Android
resources, components, assets, JNI libraries or resource references to import.
The bytecode's Android references are `android.text.TextUtils` and
`android.util.Base64`, both available below this client's minimum SDK. JDK 21
is needed to read its Java 21 bytecode; Unigram source remains Java/Kotlin JVM 17.

Production use is limited to the donor's Google App fallback, DeepL no-key
fallback and Microsoft native translator. Gson and OkHttp remain explicit
client dependencies. APK dexing and runtime provider verification must be
repeated whenever this pin changes; Java compilation alone is insufficient.

Archive SHA-256: `08cdf350bd21b6cc063a8fb0141eed6cdf06c06772c5080ca38114dce07a8f27`.
JAR SHA-256: `9e320d75f545614afc882ad21fde6f01bb6f00ee7aa1d0afc014b110fe1db4b4`.
Publisher and license: Nekogram, GPL-3.0, as declared in the pinned Maven POM.
