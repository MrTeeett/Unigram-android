#!/usr/bin/env python3
"""Run the production thread-slider controller with small host UI substitutes.

One compiler process; invoke inside the project's resource-limited build job.
This checks persistence and CPU bounds, not Android rendering or inference.
"""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
source = (ROOT / 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramChatSettingsActivity.java').read_text(encoding='utf-8')
start = source.index('} else if (key.equals("LocalTranscriptionThreads")) {')
opening = source.index('{', start)
depth, end = 1, opening + 1
while depth:
    depth += (source[end] == '{') - (source[end] == '}')
    end += 1
body = source[opening + 1:end - 1]
fixture = (ROOT / '.fork/tests/java/org/unigram/android/transcription/TranscriptionThreadSliderTest.java').read_text(encoding='utf-8')
assert fixture.count('// PRODUCTION_THREAD_SLIDER') == 1
fixture = fixture.replace('// PRODUCTION_THREAD_SLIDER', body)
java_home = os.environ.get('JAVA_HOME')
def tool(name):
    return str(Path(java_home) / 'bin' / (name + ('.exe' if os.name == 'nt' else ''))) if java_home else name

with tempfile.TemporaryDirectory(prefix='unigram-thread-slider-') as temporary:
    folder = Path(temporary)
    path = folder / 'TranscriptionThreadSliderTest.java'
    path.write_text(fixture, encoding='utf-8')
    subprocess.run([tool('javac'), '-J-Xmx256m', '-J-XX:ActiveProcessorCount=2', '-encoding', 'UTF-8', '-d', str(folder), str(path)], check=True)
    for cpus in (1, 4):
        subprocess.run([tool('java'), '-Xmx128m', '-XX:ActiveProcessorCount=' + str(cpus), '-cp', str(folder),
                        'org.unigram.android.transcription.TranscriptionThreadSliderTest', str(cpus)], check=True)
