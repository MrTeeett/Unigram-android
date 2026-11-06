#!/usr/bin/env python3
"""Run the pure Android policy test; requires an enclosing <= 4 GiB cgroup."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next((line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines()
              if line.startswith("0::")), None)
if group is None:
    raise SystemExit("A verified cgroup v2 memory limit is required")
limit = (Path("/sys/fs/cgroup") / group.lstrip("/") / "memory.max").read_text().strip()
if not limit.isdigit() or not 0 < int(limit) <= 4 * 1024 ** 3:
    raise SystemExit("Refusing compilation: hard memory.max must be <= 4 GiB")
java_home = os.environ.get("JAVA_HOME")
javac = str(Path(java_home) / "bin/javac") if java_home else shutil.which("javac")
java = str(Path(java_home) / "bin/java") if java_home else shutil.which("java")
if not java or not javac:
    raise SystemExit("JDK required")
sources = [
    ROOT / "TMessagesProj/src/main/java/org/unigram/android/settings/UnigramGeneralFilePolicy.java",
    ROOT / ".fork/tests/java/org/unigram/android/settings/UnigramGeneralFilePolicyTest.java",
]
with tempfile.TemporaryDirectory(prefix="unigram-general-java-") as output:
    subprocess.run([javac, "-J-Xmx256m", "-J-XX:ActiveProcessorCount=1", "-d", output,
                    *map(str, sources)], check=True)
    subprocess.run([java, "-Xmx128m", "-XX:ActiveProcessorCount=1", "-cp", output,
                    "org.unigram.android.settings.UnigramGeneralFilePolicyTest"], check=True)
