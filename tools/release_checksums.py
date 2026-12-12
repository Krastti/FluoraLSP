"""Refuse an incomplete native release or inconsistent asset checksum."""

import hashlib
from pathlib import Path
import re
import sys


NAMES = (
    "fluora-lsp-{version}-linux-x86_64-native.tar.gz",
    "fluora-lsp-{version}-windows-x86_64-native.zip",
    "fluora-lsp-{version}-macos-arm64-native.tar.gz",
    "fluora-lsp-linux-x64-{version}.vsix",
    "fluora-lsp-win32-x64-{version}.vsix",
    "fluora-lsp-darwin-arm64-{version}.vsix",
)


def main(directory):
    first, = directory.glob("fluora-lsp-*-linux-x86_64-native.tar.gz")
    version = re.fullmatch(r"fluora-lsp-([0-9]+\.[0-9]+\.[0-9]+(?:-[a-zA-Z0-9.-]+)?)-linux-x86_64-native\.tar\.gz",
                           first.name)
    if version is None:
        raise RuntimeError(f"Unknown Linux package filename: {first.name}")
    names = {template.format(version=version[1]) for template in NAMES}
    if {entry.name for entry in directory.iterdir()} != names | {name + ".sha256" for name in names}:
        raise RuntimeError("The release does not contain exactly three native archives and three matching VSIX")
    entries = []
    for name in sorted(names):
        digest = hashlib.sha256((directory / name).read_bytes()).hexdigest()
        expected = f"{digest}  {name}"
        if (directory / (name + ".sha256")).read_text(encoding="ascii").strip() != expected:
            raise RuntimeError(f"Wrong SHA-256 for asset {name}")
        entries.append(expected)
    (directory / "SHA256SUMS-native.txt").write_text("\n".join(entries) + "\n", encoding="ascii")
    for name in names:
        (directory / (name + ".sha256")).unlink()


if __name__ == "__main__":
    main(Path(sys.argv[1]))
