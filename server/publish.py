"""Publish an APK atomically to the directory mounted by the update server."""
import argparse
import fcntl
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path


def write_atomically(path, write):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as temp:
        temporary = Path(temp.name)
        try:
            write(temp)
            temp.flush()
            os.fsync(temp.fileno())
            temporary.chmod(0o644)
            temporary.replace(path)
        finally:
            temporary.unlink(missing_ok=True)


def publish(apk, releases, build_tools):
    subprocess.run([build_tools / "apksigner", "verify", apk], check=True)
    badging = subprocess.check_output([build_tools / "aapt2", "dump", "badging", apk], text=True)
    match = re.search(
        r"^package: name='com\.haval\.launcher' versionCode='([0-9]+)' versionName='([^']+)'",
        badging,
        re.MULTILINE,
    )
    if not match or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9 ._+\-]{0,39}", match[2]):
        raise SystemExit("Expected com.haval.launcher with a valid version")
    version = int(match[1])
    size = apk.stat().st_size
    if not 0 < size <= 100 * 1024 * 1024:
        raise SystemExit("APK size must be in the range 1 byte to 100 MiB")
    releases.mkdir(parents=True, exist_ok=True)
    with (releases / ".publish.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        return publish_version(apk, releases, version, match[2], size)


def publish_version(apk, releases, version, name, size):
    latest = releases / "latest.json"
    if latest.exists() and json.loads(latest.read_text())["versionCode"] >= version:
        raise SystemExit("versionCode must increase")
    with apk.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
        source.seek(0)
        write_atomically(releases / "apk" / f"{digest}.apk",
                         lambda target: shutil.copyfileobj(source, target))
    metadata = dict(versionCode=version, versionName=name, size=size, sha256=digest)
    write_atomically(latest, lambda target: target.write(json.dumps(metadata).encode()))
    print(f"Published {name} ({version}): {digest}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("releases", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True)
    options = parser.parse_args()
    publish(options.apk, options.releases, options.build_tools)
