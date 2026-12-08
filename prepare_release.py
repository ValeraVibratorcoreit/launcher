"""Prepare the two files to attach to a GitHub Release."""
import argparse
import hashlib
import json
import re
import shutil
import subprocess
from pathlib import Path


def prepare(apk, output, build_tools):
    subprocess.run([build_tools / "apksigner", "verify", apk], check=True)
    badging = subprocess.check_output(
        [build_tools / "aapt2", "dump", "badging", apk], text=True
    )
    match = re.search(
        r"^package: name='com\.haval\.launcher' versionCode='([0-9]+)' versionName='([^']+)'",
        badging,
        re.MULTILINE,
    )
    if not match or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9 ._+\-]{0,39}", match[2]):
        raise SystemExit("Expected com.haval.launcher with a valid version")
    size = apk.stat().st_size
    if not 0 < size <= 100 * 1024 * 1024:
        raise SystemExit("APK size must be in the range 1 byte to 100 MiB")
    output.mkdir(parents=True, exist_ok=True)
    asset = output / "launcher.apk"
    shutil.copyfile(apk, asset)
    with asset.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    metadata = dict(versionCode=int(match[1]), versionName=match[2], size=asset.stat().st_size,
                    sha256=digest)
    (output / "latest.json").write_text(json.dumps(metadata) + "\n", encoding="utf-8")
    print(f"GitHub Release assets: {asset} and {output / 'latest.json'}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True)
    args = parser.parse_args()
    prepare(args.apk, args.output, args.build_tools)
