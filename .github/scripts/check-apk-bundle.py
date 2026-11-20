"""Check the native payload of every directly installable APK."""
from pathlib import Path
import sys
from zipfile import ZipFile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"}
LIBRARIES = {"libgojni.so", "libtmessages.49.so", "libtwidget.so", "libunigram_whisper.so"}
GGUF_ABIS = {"arm64-v8a", "x86_64"}


def check(directory):
    for abi in sorted(ABIS | {"universal"}):
        path = directory / ("Unigram.apk" if abi == "universal" else f"Unigram-{abi}.apk")
        expected = ABIS if abi == "universal" else {abi}
        with ZipFile(path) as apk:
            files = {name for name in apk.namelist() if name.startswith("lib/") and name.endswith(".so")}
        actual = {name.split("/")[1] for name in files}
        if actual != expected:
            raise ValueError(f"{path.name} contains ABIs {actual}, expected {expected}")
        required = {f"lib/{arch}/{lib}" for arch in expected for lib in LIBRARIES}
        required.update(f"lib/{arch}/libunigram_gguf.so" for arch in expected & GGUF_ABIS)
        missing = required - files
        if missing:
            raise ValueError(f"{path.name} is missing {', '.join(sorted(missing))}")
        print(f"{path.name} contains all required native libraries for {', '.join(sorted(actual))}")


if __name__ == "__main__":
    check(Path(sys.argv[1]))
