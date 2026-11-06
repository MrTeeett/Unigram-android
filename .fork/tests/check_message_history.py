#!/usr/bin/env python3
"""Host JVM archive tests; run inside the verified 4 GiB process-tree cgroup."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next(line[3:] for line in Path('/proc/self/cgroup').read_text().splitlines() if line.startswith('0::'))
cgroup = Path('/sys/fs/cgroup') / group.lstrip('/')
limit = (cgroup / 'memory.max').read_text().strip()
if (not limit.isdigit() or not 0 < int(limit) <= 4 * 1024 ** 3
        or (cgroup / 'memory.swap.max').read_text().strip() != '0'):
    raise SystemExit('Refusing compilation without verified memory.max <= 4 GiB and swap 0')
jdk = Path(os.environ['JAVA_HOME']) / 'bin'
with tempfile.TemporaryDirectory(prefix='unigram-history-tests-') as directory:
    sources = [ROOT / 'TMessagesProj/src/main/java/org/unigram/android/history/UnigramHistoryArchive.java',
               ROOT / '.fork/tests/java/org/unigram/android/history/UnigramHistoryArchiveTest.java']
    subprocess.run([str(jdk / 'javac'), '-J-Xmx256m', '-J-XX:ActiveProcessorCount=1',
                    '--release', '8', '-encoding', 'UTF-8', '-d', directory, *map(str, sources)], check=True)
    subprocess.run([str(jdk / 'java'), '-Xmx256m', '-XX:ActiveProcessorCount=1', '-cp', directory,
                    'org.unigram.android.history.UnigramHistoryArchiveTest'], check=True)
