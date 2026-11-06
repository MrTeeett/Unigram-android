# Android build diagnostics and dependency compatibility

## Release R8 optional dependency references — 16 October 2026

The supplied `assembleAfatRelease` build reached R8 and failed on 29 missing
classes referenced by JSch, dnsjava and SLF4J. JSch's packaged manifest marks
its JNA/Pageant, Log4j, JGSS and junixsocket integrations as optional. Unigram's SSH
setup explicitly selects password or public-key authentication over TCP;
these desktop integrations are not used. The dnsjava references are a generated
Lombok annotation and the JVM's legacy resolver SPI. SLF4J 1.7 supports an absent
binding by falling back to its no-op logger.

`.fork/gradle/dependency-consumer-rules.pro` lists only those exact missing
classes. `TMessagesProj` exports the rules to all APK consumers, alongside the
existing transcription rules. JSch's reflection keep rules, dependency versions,
R8 shrinking and diagnostics for other missing classes remain enabled.
This follows Android's guidance for
[JVM-only and compile-time dependency references](https://developer.android.com/build/releases/agp-7-0-0-release-notes#missing-class-warnings-in-r8-shrinker).

The focused verification task is `:TMessagesProj_App:minifyAfatReleaseWithR8`,
using the existing compiled Release inputs inside the verified memory scope.
It reproduced the same 29 missing-class errors before the fix, then completed
with `BUILD SUCCESSFUL` after it (one worker, verified 10 GiB hard limit,
swap disabled). The library's own R8 task and Java compilation were up to date;
only consumer-rule export and the application R8 stage were rerun.
Full APK packaging and SSH/DNS device acceptance are separate checks.
The SDK XML, unused native variables, Java 8 target and JVM service-provider
warnings in the supplied log are not the fatal R8 missing-class error.

## Workspace Ninja worker mismatch — 14 October 2026

The workspace Makefile separates Gradle `BUILD_JOBS` from `ANDROID_NATIVE_JOBS`.
Native jobs default to `min(BUILD_JOBS, 4)`, matching the existing Ninja wrapper's
accepted range. `BUILD_JOBS=6` uses six Gradle workers and four native jobs; an
explicit `ANDROID_NATIVE_JOBS=1..4` is supported. Invalid values fail before Gradle
starts. Agent builds retain the verified 4-GiB process-tree limit, swap zero and
one worker/job. The workspace Makefile and `.build-safety/README.md` own this local
build-helper correction.

## Provenance

The supplied `afatDebug` log ends with `BUILD SUCCESSFUL`. Its native warnings,
resource warnings, manifest merge markers and navigation deprecation warning
come from the Telegram baseline
`62b56a07ca7e30e39f7fd00a6728d6bbd716ca1c`, rather than the new message archive or
profile encryption code. The warned sections of `ConnectionsManager.cpp` are
outside the profile initialization changes.

Java 8 target warnings appear when the APK modules' inherited Java 8 settings
are used with the current JDK 21 build environment. The library already uses
Java 17 through the Unigram translation configuration; the APK modules now use the
same source and bytecode level. This does not change the required build JDK,
Android SDK levels, NDK version or desugaring dependency.

The JLatexMath warnings belong to the pinned submodule
`TMessagesProj/lib/jlatexmath`, baseline
`919e50b2f6f64b04b712cdb13d558ff9ecf9c8ed`. The dependency uses the original
public `dkaraush/jlatexmath-android` repository and that baseline commit.
Its two Gradle assignment deprecations are accepted: the supplied build
succeeded, and maintaining a separate dependency fork only to remove those
warnings was rejected on 8 October 2026.

## Corrections

| Area | Correction |
| --- | --- |
| JSON11 and VoIP moves | Qualify active calls as `std::move` and include `<utility>`. |
| JVM attachment | Remove an unused environment lookup and check the attachment result. |
| WebRTC fields | Attach the thread guard to the H265 tracker declaration; print pointers with `%p`. |
| FFmpeg audio | Use `av_packet_alloc`/`av_packet_free` with allocation failure handling; remove unused sample variables and guard the constant macro. The packet does not own the Java input buffer. |
| Images and VoIP buffers | Replace variable length arrays with sized vectors and use `.data()` at pointer APIs. Empty JNI arrays skip region writes. |
| Native logging | Use portable 64 bit and `size_t` formats; pass generated log text through `%s`; construct the unknown data saving error as a string. |
| Network code | Make the scheduled callback return `void`, use an unsigned base64 table index and spell out existing boolean precedence. |
| Native declarations | Remove unused constants/counters and a dead pixel format helper; limit the priority member to Apple, add overrides and fix constructor order and C++ helper linkage. |
| VoIP adapter | Explicitly select its existing Android log macros and remove the move of a returned temporary. |
| Event logging | Use the supported default `RtcEventLogFactory` constructor; its old parameter was unused. |
| CMake | Declare the existing C/C++ project explicitly. |
| Java | Add the missing `@Deprecated` annotation. |
| Gradle | Use property assignments at the locations identified in the problems report and their APK counterparts; capture visibility task inputs during configuration. |
| Manifests | Remove unused merge replacements, retaining permissions and disabled analytics components. |

The English resource changes cover all 40 names reported in the log:

- 37 strings now have explicit argument positions. Implicit indices are counted
  independently of explicit indices, preserving the `%2$s` / `%d` combination
  used by `Gift2InfoOutConverted`.
- Three `StarRatingDescription` strings are marked `formatted="false"` because
  `LocaleController.formatSpannable` substitutes spans itself and treats
  percentage signs literally. Their text and percentages are unchanged.
- Nine missing plural defaults alias the corresponding `_other` resource,
  allowing the existing locale translations to be packaged.
- 31 obsolete translations without defaults are removed from four locale files.
  These entries were already discarded by AAPT; live strings remain intact.

Compiler and resource warning checks remain enabled.

## Verification and remaining diagnostics

Verification is limited to source inspection, XML and format argument checks,
fork ownership/budget validation and existing checks that do not compile code.
No Gradle, CMake, native compilation, Java compilation or packaging was run for
these corrections, as requested. The earlier successful APK log does not
verify this patch.

The D8 warnings about `zzl`/`zzm` companions originate in the external
`play-services-recaptchabase-16.1.0` runtime JAR. Its binary and dependency
version are unchanged. Generic Java notes about deprecated APIs and unchecked
operations may also remain; the log does not provide individual diagnostics
for those notes. The concrete Gradle deprecations present in the supplied
problems report have been corrected, without upgrading plugins or Gradle.

When the user builds and runs this patch, check the reported warning sites on
all supported ABIs, audio/video playback and calls, image blur/gradients, the
Stars text, localized plurals and private/public visibility checks. Runtime
verification remains outstanding.
