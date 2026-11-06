"""Replay the shared round-video camera choice without opening a camera."""
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
COMPONENTS = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Components"
block = runpy.run_path(str(Path(__file__).with_name("check_animated_text.py")))["block"]
source = (COMPONENTS / "InstantCameraViewBase.java").read_text(encoding="utf-8")
methods = "\n".join(block(source, source.index(signature)) for signature in (
    "public final void setNextCameraFront(boolean front)",
    "protected final boolean consumeNextCameraFront()",
))
for name in ("InstantCameraView.java", "InstantCameraView2.java"):
    assert "consumeNextCameraFront()" in (COMPONENTS / name).read_text(encoding="utf-8")

harness = """
public final class CameraChoiceTest {
    private Boolean nextCameraFront;
    METHODS
    public static void main(String[] args) {
        boolean[][] expected = {{true, true, true}, {false, false, false}, {true, false, true}};
        for (int mode = 0; mode < 3; mode++) {
            org.unigram.android.settings.UnigramChatSettings.mode = mode;
            for (int hint = 0; hint < 3; hint++) {
                CameraChoiceTest camera = new CameraChoiceTest();
                if (hint != 0) camera.setNextCameraFront(hint == 2);
                if (camera.consumeNextCameraFront() != expected[mode][hint]) throw new AssertionError("camera choice");
                if (camera.nextCameraFront != null) throw new AssertionError("hint retained");
            }
        }
        org.unigram.android.settings.UnigramChatSettings.mode = 2;
        CameraChoiceTest camera = new CameraChoiceTest();
        camera.setNextCameraFront(false);
        if (camera.consumeNextCameraFront() || !camera.consumeNextCameraFront()) throw new AssertionError("one-shot hint");
        System.out.println("Camera choices: 9 cases and one-shot reset passed (no hardware capture)");
    }
}
""".replace("METHODS", methods)
settings = """
package org.unigram.android.settings;
public final class UnigramChatSettings {
    public static int mode;
    public static int integer(String key) {
        if (!key.equals("CameraInVideoMessages")) throw new AssertionError(key);
        return mode;
    }
}
"""
jdk = Path(os.environ["JAVA_HOME"]) / "bin"
suffix = ".exe" if os.name == "nt" else ""
with tempfile.TemporaryDirectory(prefix="unigram-camera-choice-") as temporary:
    output = Path(temporary)
    sources = [output / "CameraChoiceTest.java", output / "UnigramChatSettings.java"]
    for path, text in zip(sources, (harness, settings)):
        path.write_text(text, encoding="utf-8")
    subprocess.run([str(jdk / ("javac" + suffix)), "-J-Xmx256m", "-J-XX:ActiveProcessorCount=1", "-d", str(output), *map(str, sources)], check=True)
    subprocess.run([str(jdk / ("java" + suffix)), "-Xmx128m", "-XX:ActiveProcessorCount=1", "-cp", str(output), "CameraChoiceTest"], check=True)
