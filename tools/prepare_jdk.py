"""Download the pinned Temurin release and expose it to later CI steps."""

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys


FILES = {
    "linux-x86_64": ("x64_linux", "tar.gz", "bb8a93f9ae6e7a693b2b721e85dbeff26ae1a77447985a8d7afcdd9c7cf6222e"),
    "windows-x86_64": ("x64_windows", "zip", "bbebea1469996b276683c9299c227b294f85c847039c82633218186a4ad4fbf2"),
    "macos-arm64": ("aarch64_mac", "tar.gz", "48067f2b7c958ed104a9d8a5749be7d25220b0a356b4d2d1bcfaab3e16ad0b14"),
}
TAG = "jdk-21.0.13.1%2B2"
VERSION = "21.0.13.1_2"


def main():
    platform, extension, expected = FILES[sys.argv[1]]
    root = Path(os.environ["RUNNER_TEMP"]) / "fluora-temurin"
    root.mkdir(exist_ok=True)
    name = f"OpenJDK21U-jdk_{platform}_hotspot_{VERSION}.{extension}"
    archive = root / name
    url = f"https://github.com/adoptium/temurin21-binaries/releases/download/{TAG}/{name}"
    subprocess.run(
        ["curl", "--fail", "--silent", "--show-error", "--location", "--retry", "3",
         "--max-time", "180", "--output", str(archive), url],
        check=True,
    )
    with archive.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if actual != expected:
        raise RuntimeError(f"Unverified JDK: {name}")
    shutil.unpack_archive(archive, root / "jdk")
    (java_base,) = (root / "jdk").rglob("java.base.jmod")
    home = java_base.parent.parent
    print(f"Temurin JDK: {home}")
    with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as file:
        file.write(f"JAVA_HOME={home}\n")
    with open(os.environ["GITHUB_PATH"], "a", encoding="utf-8") as file:
        file.write(f"{home / 'bin'}\n")


if __name__ == "__main__":
    main()
