#!/usr/bin/env python3
"""Write a Unigram update manifest beside a signed, universal APK."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def manifest(apk, channel, storage):
    if storage == "branch" and channel != "dev":
        raise ValueError("Only dev packages can live on the branch")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,180}\.apk", apk.name):
        raise ValueError("Use a simple ASCII APK filename")
    size = apk.stat().st_size
    if not 0 < size <= 1024**3:
        raise ValueError("APK must be 1 byte to 1 GiB")
    subprocess.run(["apksigner", "verify", str(apk)], check=True)
    badging = subprocess.check_output(["aapt", "dump", "badging", str(apk)], encoding="utf-8")
    fields = dict(re.findall(r"(\w+)='([^']*)'", badging.splitlines()[0]))
    package = fields["name"]
    build = int(fields["versionCode"])
    version = fields["versionName"]
    if ("split" in fields or not re.fullmatch(r"org\.unigram\.messenger(?:\.[a-zA-Z0-9_]+)*", package)
            or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+-]{0,47}", version)
            or not 0 < build <= 2147483647):
        raise ValueError("Unexpected package, version or split APK")
    digest = hashlib.sha256()
    with apk.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return dict(channel=channel, storage=storage, package=package, version=version,
                build=build, file=apk.name, size=size, sha256=digest.hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--channel", choices=("stable", "dev"), required=True)
    parser.add_argument("--storage", choices=("release", "branch"), default="release")
    args = parser.parse_args()
    data = manifest(args.apk.resolve(), args.channel, args.storage)
    output = args.apk.with_name(data["package"] + ".json")
    output.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
    print(output)
