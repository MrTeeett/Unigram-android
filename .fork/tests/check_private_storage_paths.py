#!/usr/bin/env python3
"""Test production private-directory resolution with filesystem-backed OS adapters."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
group = next((line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines()
              if line.startswith("0::")), None)
if not group:
    raise SystemExit("Refusing compilation: cgroup v2 is required")
cgroup = Path("/sys/fs/cgroup") / group.lstrip("/")
limit = (cgroup / "memory.max").read_text().strip()
if not limit.isdigit() or not 0 < int(limit) <= 4 * 1024 ** 3 or (cgroup / "memory.swap.max").read_text().strip() != "0":
    raise SystemExit("Refusing compilation: verified <=4 GiB cgroup and zero swap required")

jdk = Path(os.environ["JAVA_HOME"]) / "bin"
with tempfile.TemporaryDirectory(prefix="unigram-private-paths-") as temporary:
    output = Path(temporary)
    adapters = output / "adapters/android/system"
    adapters.mkdir(parents=True)
    # Android's native methods cannot run on a JVM. Only these OS adapters are
    # replaced; real host symlinks and the production Java resolver are used.
    (adapters / "ErrnoException.java").write_text("""package android.system;
public class ErrnoException extends Exception {
 public final int errno;
 public ErrnoException(int errno) { this.errno = errno; }
}
""")
    (adapters / "OsConstants.java").write_text("""package android.system;
public class OsConstants { public static final int ENOENT = 2, EINVAL = 22; }
""")
    (adapters / "Os.java").write_text("""package android.system;
import java.nio.file.*;
public class Os {
 public static String readlink(String path) throws ErrnoException {
  try { return Files.readSymbolicLink(Path.of(path)).toString(); }
  catch (NoSuchFileException failure) { throw new ErrnoException(OsConstants.ENOENT); }
  catch (NotLinkException failure) { throw new ErrnoException(OsConstants.EINVAL); }
  catch (java.io.IOException failure) { throw new ErrnoException(13); }
 }
}
""")
    sources = sorted(adapters.glob("*.java"))
    sources += [ROOT / "TMessagesProj/src/main/java/org/unigram/android/security/UnigramPrivateStorage.java",
                ROOT / ".fork/tests/java/org/unigram/android/security/PrivateStoragePathTest.java"]
    subprocess.run([str(jdk / "javac"), "-J-Xmx256m", "-J-XX:ActiveProcessorCount=1",
                    "-d", str(output), *map(str, sources)], check=True)
    subprocess.run([str(jdk / "java"), "-Xmx128m", "-XX:ActiveProcessorCount=1",
                    "-cp", str(output), "org.unigram.android.security.PrivateStoragePathTest",
                    str(output / "fixtures")], check=True)
