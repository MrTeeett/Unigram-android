"""Exercise the five APK outputs independently of Gradle and the Android SDK."""
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import collect_apks as apks


class ApkBundleTest(unittest.TestCase):
    def test_only_complete_bundles_are_exported(self):
        info = dict(package="org.unigram.messenger", version="1", build=1, sha256="test")
        with tempfile.TemporaryDirectory() as temp, patch.object(apks, "manifest", return_value=info):
            root = Path(temp)
            for label in sorted(apks.ABIS | {"universal"}):
                with ZipFile(root / f"{label}.apk", "w") as archive:
                    for abi in apks.ABIS if label == "universal" else [label]:
                        for library in apks.LIBRARIES:
                            archive.writestr(f"lib/{abi}/{library}", b"so")
                        if abi in {"arm64-v8a", "x86_64"}:
                            archive.writestr(f"lib/{abi}/libunigram_gguf.so", b"so")
            apks.collect(root, root / "dist")
            self.assertEqual({f.name for f in (root / "dist").iterdir()},
                             {"Unigram.apk"} | {f"Unigram-{abi}.apk" for abi in apks.ABIS})
            with ZipFile(root / "x86_64.apk", "w") as archive:
                for library in apks.LIBRARIES:
                    archive.writestr(f"lib/x86_64/{library}", b"so")
            with self.assertRaisesRegex(ValueError, "libunigram_gguf.so"):
                apks.collect(root, root / "invalid")
            self.assertFalse((root / "invalid").exists())
            (root / "x86_64.apk").unlink()
            with self.assertRaisesRegex(ValueError, "Incomplete"):
                apks.collect(root, root / "invalid")


if __name__ == "__main__":
    unittest.main()
