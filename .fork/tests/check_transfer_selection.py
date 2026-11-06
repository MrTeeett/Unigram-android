#!/usr/bin/env python3
"""Compile and run field-selection regressions under a verified cgroup limit."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next(line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines()
             if line.startswith("0::"))
control = Path("/sys/fs/cgroup") / group.lstrip("/")
limit = (control / "memory.max").read_text().strip()
swap = (control / "memory.swap.max").read_text().strip()
if limit == "max" or int(limit) > 4 * 1024 ** 3 or swap != "0":
    raise SystemExit("Run inside an OS cgroup with MemoryMax <= 4 GiB and MemorySwapMax=0.")
with tempfile.TemporaryDirectory(prefix="unigram-transfer-selection-") as directory:
    dest = Path(directory)
    compiler = str(Path(os.environ["JAVA_HOME"]) / "bin/javac") if os.environ.get("JAVA_HOME") else shutil.which("javac")
    if not compiler:
        raise SystemExit("Set JAVA_HOME to the JDK used by the Android build.")
    javac = Path(compiler)
    java = javac.with_name("java")
    sources = ROOT / "TMessagesProj/src/main/java"
    subprocess.run([str(javac), "-J-Xmx192m", "-J-XX:ActiveProcessorCount=1",
                    "-encoding", "UTF-8", "-d", str(dest),
                    str(sources / "org/unigram/shared/contracts/UnigramSettingsSync.java"),
                    str(sources / "org/unigram/android/settings/UnigramSettingsTransferSelection.java"),
                    str(ROOT / ".fork/tests/java/org/unigram/android/settings/UnigramSettingsTransferSelectionTest.java")],
                   check=True)
    subprocess.run([str(java), "-Xmx192m", "-XX:ActiveProcessorCount=1", "-cp", str(dest),
                    "org.unigram.android.settings.UnigramSettingsTransferSelectionTest"], check=True)
