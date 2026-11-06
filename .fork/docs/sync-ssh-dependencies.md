# SSH setup dependencies

The native server setup wizard uses `com.github.mwiede:jsch:2.28.7` with
`org.bouncycastle:bcprov-jdk18on:1.85.2`, matching JSch's optional dependency.
Versions are pinned in `TMessagesProj/build.gradle`; dependency resolution and
APK/runtime compatibility still need the user's build and device checks.

JSch is distributed under BSD-3-Clause, with its bundled JZlib BSD and jBCrypt
ISC notices. Bouncy Castle uses its MIT-style license. Copies are packaged as
Android assets in `src/main/assets/unigram-sync-licenses/`.

Upstream sources:

- [JSch 2.28.7 source and dependency declaration](https://github.com/mwiede/jsch/tree/jsch-2.28.7).
- [JSch license](https://github.com/mwiede/jsch/blob/jsch-2.28.7/LICENSE.txt),
  [JZlib notice](https://github.com/mwiede/jsch/blob/jsch-2.28.7/LICENSE.JZlib.txt),
  [jBCrypt notice](https://github.com/mwiede/jsch/blob/jsch-2.28.7/LICENSE.jBCrypt.txt).
- [Bouncy Castle license](https://www.bouncycastle.org/licence.html).

The wizard uses the library's modern algorithm defaults and lightweight
Bouncy Castle implementations. It does not replace Android's global security
provider or enable obsolete SSH algorithms. JSch's reflectively selected
algorithm classes and the sync JNI entry points are retained by R8 rules.
