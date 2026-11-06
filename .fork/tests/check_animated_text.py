#!/usr/bin/env python3
"""Replay real AnimatedTextView setters on a deterministic host animation clock.

Only the Android drawing surface is stubbed. Both production setters and the
view's animation completion callback are copied verbatim into the host fixture.
This compiles a small test fixture with a JDK; it does not build the Android app.
"""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Components/AnimatedTextView.java"
FIXTURE = ROOT / ".fork/tests/java/org/telegram/ui/Components/AnimatedTextQueueTest.java"


def block(source, start):
    """Read a Java block without counting braces inside strings or comments."""
    opening = source.index("{", start)
    depth = 0
    tokens = r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/|[{}]'
    for match in re.finditer(tokens, source[opening:]):
        token = match.group()
        if token == "{":
            depth += 1
        elif token == "}":
            depth -= 1
            if depth == 0:
                return source[start:opening + match.end()]
    raise ValueError("Unclosed Java block")


def render(source):
    signature = "public void setText(CharSequence text, boolean animated, boolean moveDown)"
    setters = [match.start() for match in re.finditer(re.escape(signature), source)]
    if len(setters) != 2:
        raise ValueError("Expected the drawable and view setters")
    callback = "drawable.setOnAnimationFinishListener(() -> "
    if source.count(callback) != 1:
        raise ValueError("Expected one view completion callback")
    callback_start = source.index("{", source.index(callback))
    result = FIXTURE.read_text(encoding="utf-8")
    for marker, body in (
        ("/* DRAWABLE_SETTER */", block(source, setters[0])),
        ("/* VIEW_SETTER */", block(source, setters[1])),
        ("/* VIEW_FINISH */", block(source, callback_start)),
        ("/* HEIGHT_HELPERS */", "\n".join(block(source, source.index(signature)) for signature in (
            "private void resetCurrentHeight()", "private void resetOldHeight()",
            "private void includeCurrentPartHeight(Part part)", "private void includeOldPartHeight(Part part)",
        ))),
    ):
        if result.count(marker) != 1:
            raise ValueError("Missing or duplicate fixture marker: " + marker)
        result = result.replace(marker, body)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=SOURCE)
    args = parser.parse_args()
    java_home = os.environ.get("JAVA_HOME")
    suffix = ".exe" if os.name == "nt" else ""
    javac = str(Path(java_home) / ("bin/javac" + suffix)) if java_home else shutil.which("javac")
    java = str(Path(java_home) / ("bin/java" + suffix)) if java_home else shutil.which("java")
    if not javac or not java:
        raise SystemExit("JDK required for the isolated host test")
    with tempfile.TemporaryDirectory(prefix="unigram-animated-text-") as directory:
        output = Path(directory)
        harness = output / "AnimatedTextQueueTest.java"
        harness.write_text(render(args.source.read_text(encoding="utf-8")), encoding="utf-8")
        subprocess.run([javac, "-J-Xmx256m", "-J-XX:ActiveProcessorCount=1", "-encoding", "UTF-8",
                        "-d", str(output), str(harness)], check=True)
        subprocess.run([java, "-Xmx128m", "-XX:ActiveProcessorCount=1", "-cp", str(output),
                        "org.telegram.ui.Components.AnimatedTextQueueTest"], check=True)


if __name__ == "__main__":
    main()
