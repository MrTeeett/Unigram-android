"""Verify the universal and per-ABI release APKs before upload."""
from pathlib import Path
import shutil
import zipfile

from package_update import manifest


ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
LIBRARIES = {"libtmessages.49.so", "libtwidget.so", "libunigram_whisper.so", "libgojni.so"}


def collect(source, destination):
    remaining = {frozenset([abi]): abi for abi in ABIS}
    remaining[frozenset(ABIS)] = "universal"
    builds = set()
    files = []
    for apk in sorted(source.glob("*.apk")):
        info = manifest(apk, "dev", "release")
        if info["package"] != "org.unigram.messenger":
            raise ValueError(f"Unexpected package in {apk}")
        builds.add((info["version"], info["build"]))
        with zipfile.ZipFile(apk) as archive:
            names = set(archive.namelist())
        abis = {name.split("/")[1] for name in names if name.startswith("lib/") and name.endswith(".so")}
        label = remaining.pop(frozenset(abis), None)
        if label is None:
            raise ValueError(f"Unexpected or duplicate ABI set in {apk}: {sorted(abis)}")
        required = {f"lib/{abi}/{lib}" for abi in abis for lib in LIBRARIES}
        required.update(f"lib/{abi}/libunigram_gguf.so" for abi in abis & {"arm64-v8a", "x86_64"})
        missing = required - names
        if missing:
            raise ValueError(f"Missing native libraries in {apk}: {sorted(missing)}")
        name = "Unigram.apk" if label == "universal" else f"Unigram-{label}.apk"
        files.append((apk, name, info["sha256"]))
    if remaining or len(builds) != 1:
        raise ValueError(f"Incomplete or inconsistent builds: {builds}, missing {list(remaining.values())}")
    destination.mkdir(parents=True, exist_ok=True)
    for apk, name, digest in files:
        shutil.copyfile(apk, destination / name)
        print(f"{digest}  {name}")


if __name__ == "__main__":
    collect(Path("TMessagesProj_App/build/outputs/apk/afat/release"), Path("dist"))
