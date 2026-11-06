#!/usr/bin/env python3
"""Run the real frame scheduler against a deterministic VSYNC host (requires JDK)."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
STUBS = {
    "android/os/Looper.java": """
package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper myLooper() { return MAIN; }
    public static Looper getMainLooper() { return MAIN; }
}
""",
    "android/view/Choreographer.java": """
package android.view;
import java.util.ArrayList;
import java.util.List;
public final class Choreographer {
    public interface FrameCallback { void doFrame(long time); }
    private static final Choreographer INSTANCE = new Choreographer();
    private final List<FrameCallback> pending = new ArrayList<>();
    private long time = 1000000000L;
    public static Choreographer getInstance() { return INSTANCE; }
    public void postFrameCallback(FrameCallback callback) { pending.add(callback); }
    public void removeFrameCallback(FrameCallback callback) { pending.removeIf(item -> item == callback); }
    public int pendingFrames() { return pending.size(); }
    public void tick() {
        time += 20000000L;
        List<FrameCallback> callbacks = new ArrayList<>(pending);
        pending.clear();
        for (FrameCallback callback : callbacks) callback.doFrame(time);
    }
}
""",
    "android/view/View.java": """
package android.view;
public class View {
    public int invalidations;
    public Runnable onInvalidate;
    public void invalidate() { ++invalidations; if (onInvalidate != null) onInvalidate.run(); }
}
""",
    "android/graphics/drawable/Drawable.java": """
package android.graphics.drawable;
public class Drawable {
    public int invalidations;
    public Runnable onInvalidate;
    public void invalidateSelf() { ++invalidations; if (onInvalidate != null) onInvalidate.run(); }
}
""",
    "org/telegram/messenger/BuildConfig.java": """
package org.telegram.messenger;
public final class BuildConfig {
    public static final boolean DEBUG_PRIVATE_VERSION = true;
    public static final boolean DEBUG_VERSION = true;
}
""",
}

for package, name, key_type in (
    ("android.util", "SparseArray", "int"),
    ("androidx.collection", "SparseArrayCompat", "int"),
    ("androidx.collection", "LongSparseArray", "long"),
):
    boxed = "Integer" if key_type == "int" else "Long"
    STUBS[package.replace(".", "/") + "/" + name + ".java"] = f"""
package {package};
import java.util.ArrayList;
import java.util.TreeMap;
public class {name}<T> {{
    private final TreeMap<{boxed}, T> values = new TreeMap<>();
    public T get({key_type} key) {{ return values.get(key); }}
    public void put({key_type} key, T value) {{ values.put(key, value); }}
    public void remove({key_type} key) {{ values.remove(key); }}
    public int size() {{ return values.size(); }}
    public T valueAt(int index) {{ return new ArrayList<>(values.values()).get(index); }}
    public void removeAt(int index) {{ values.remove(new ArrayList<>(values.keySet()).get(index)); }}
}}
"""

for annotation in ("NonNull", "Nullable"):
    STUBS[f"androidx/annotation/{annotation}.java"] = f"""
package androidx.annotation;
import java.lang.annotation.*;
@Target({{ElementType.TYPE_USE, ElementType.PARAMETER, ElementType.METHOD, ElementType.FIELD}})
public @interface {annotation} {{}}
"""


def main():
    java_home = os.environ.get("JAVA_HOME")
    suffix = ".exe" if os.name == "nt" else ""
    javac = str(Path(java_home) / ("bin/javac" + suffix)) if java_home else shutil.which("javac")
    java = str(Path(java_home) / ("bin/java" + suffix)) if java_home else shutil.which("java")
    if not javac or not java:
        raise SystemExit("JDK required")
    sources = [JAVA / "org/telegram/messenger/utils/Choreographer60FpsContent.java"]
    sources += [JAVA / f"me/vkryl/core/reference/{name}.java"
                for name in ("ReferenceList", "ReferenceCreator", "ReferenceUtils")]
    sources.append(ROOT / ".fork/tests/java/org/telegram/messenger/utils/Choreographer60FpsContentTest.java")
    with tempfile.TemporaryDirectory(prefix="unigram-frame-scheduler-") as temporary:
        output = Path(temporary)
        for name, source in STUBS.items():
            path = output / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(source, encoding="utf-8")
            sources.append(path)
        subprocess.run([javac, "-J-Xmx256m", "-J-XX:ActiveProcessorCount=1", "-encoding", "UTF-8",
                        "-d", str(output), *map(str, sources)], check=True)
        subprocess.run([java, "-Xmx128m", "-XX:ActiveProcessorCount=1", "-cp", str(output),
                        "org.telegram.messenger.utils.Choreographer60FpsContentTest"], check=True)


if __name__ == "__main__":
    main()
