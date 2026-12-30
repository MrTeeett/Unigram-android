#!/usr/bin/env python3
"""Run production Java/Kotlin crypto boundaries with JVM platform adapters."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next((line[3:] for line in Path('/proc/self/cgroup').read_text().splitlines()
              if line.startswith('0::')), None)
limit = (Path('/sys/fs/cgroup') / group.lstrip('/') / 'memory.max').read_text().strip() if group else ''
if not limit.isdigit() or not 0 < int(limit) <= 4 * 1024 ** 3:
    raise SystemExit('Refusing compilation: verified <=4 GiB cgroup required')
jdk = Path(os.environ['JAVA_HOME']) / 'bin'
sdk = Path(os.environ['ANDROID_SDK_ROOT']) / 'platforms/android-35/android.jar'
if not sdk.is_file():
    sdk = sorted((Path(os.environ['ANDROID_SDK_ROOT']) / 'platforms').glob('*/android.jar'))[-1]
classes = ROOT / 'TMessagesProj/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
kotlin = ROOT / 'TMessagesProj/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes'
if not (classes / 'org/unigram/android/security/UnigramEncryptedMedia.class').is_file():
    raise SystemExit('Compile :TMessagesProj:compileDebugJavaWithJavac first')
for relative in [
    'org/unigram/android/security/UnigramDeviceProfile.java',
    'org/unigram/android/security/UnigramEncryptionMode.java',
    'org/unigram/android/security/UnigramEncryptedPreferences.java',
    'org/unigram/android/security/UnigramProfileFiles.java',
    'org/unigram/android/security/UnigramEncryptedMedia.java',
    'org/telegram/messenger/secretmedia/EncryptedFileInputStream.java',
    'org/unigram/android/translation/donor/utils/SecureEndpoint.kt',
    'org/unigram/android/translation/donor/utils/HttpClient.kt',
]:
    source = ROOT / 'TMessagesProj/src/main/java' / relative
    compiled = (kotlin if source.suffix == '.kt' else classes) / Path(relative).with_suffix('.class')
    if not compiled.is_file() or compiled.stat().st_mtime_ns < source.stat().st_mtime_ns:
        raise SystemExit(f'Recompile stale production class: {relative}')
dependencies = Path(os.environ.get('GRADLE_USER_HOME', ROOT.parent / '.gradle-baseline')) / 'caches/modules-2/files-2.1'
jars = []
for group_name, artifact in [('com.squareup.okhttp3', 'okhttp'), ('com.squareup.okio', 'okio-jvm'),
                             ('org.jetbrains.kotlin', 'kotlin-stdlib')]:
    choices = sorted((dependencies / group_name / artifact).glob('*/*/*.jar'))
    if not choices:
        raise SystemExit(f'Cached dependency missing: {artifact}')
    jars.append(choices[-1])
with tempfile.TemporaryDirectory(prefix='nx-encryption-java-') as output:
    classpath = os.pathsep.join(map(str, [classes, kotlin, sdk, *jars]))
    sources = sorted((ROOT / '.fork/tests/security_stubs/java').rglob('*.java'))
    sources += [ROOT / '.fork/tests/java/org/unigram/android/security/EncryptionBoundaryTest.java']
    subprocess.run([str(jdk / 'javac'), '-J-Xmx256m', '-J-XX:ActiveProcessorCount=1',
                    '-cp', classpath, '-d', output, *map(str, sources)], check=True)
    subprocess.run([str(jdk / 'java'), '-Xmx384m', '-XX:ActiveProcessorCount=1',
                    '-cp', output + os.pathsep + classpath,
                    'org.unigram.android.security.EncryptionBoundaryTest', output + '/profile'], check=True)
