"""Package and test a platform VSIX from its matching native installation."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path(__file__).resolve().parents[1]
PLATFORMS = {
    "linux-x86_64": ("linux-x64", "fluora-lsp", "libfluora_lsp_jni.so"),
    "windows-x86_64": ("win32-x64", "fluora-lsp.exe", "fluora_lsp_jni.dll"),
    "macos-arm64": ("darwin-arm64", "fluora-lsp", "libfluora_lsp_jni.dylib"),
}


def npm(arguments, cwd):
    command = ["npm", *arguments]
    if os.name == "nt":
        command = [str(Path(os.environ["SystemRoot"]) / "System32/cmd.exe"),
                   "/d", "/c", "call", *command]
    subprocess.run(command, cwd=cwd, check=True)


def verify_and_extract(vsix, destination, target, version, executable, library, native):
    prefix = "extension/server/"
    with zipfile.ZipFile(vsix) as archive:
        manifest = ET.fromstring(archive.read("extension.vsixmanifest"))
        identity = manifest.find(".//{*}Identity")
        if identity is None or any(identity.get(key) != value for key, value in {
            "Id": "fluora-lsp", "Publisher": "krastti", "Version": version, "TargetPlatform": target,
        }.items()):
            raise RuntimeError(f"Unexpected VSIX identity: {identity.attrib if identity is not None else None}")
        manifest_json = json.loads(archive.read("extension/package.json"))
        if manifest_json.get("version") != version or manifest_json.get("activationEvents") != ["onLanguage:fluora"]:
            raise RuntimeError("VS Code package version or activation does not match the native server")
        names = {name for name in archive.namelist() if name.startswith(prefix) and not name.endswith("/")}
        if names != {prefix + executable, prefix + library}:
            raise RuntimeError(f"Incorrect native payload: {sorted(names)}")
        archive.getinfo("extension/node_modules/vscode-languageclient/lib/node/main.js")
        if not any(name.startswith("extension/licenses/") for name in archive.namelist()):
            raise RuntimeError("Missing native runtime license notices")
        for file in (executable, library):
            entry = archive.getinfo(prefix + file)
            mode = (entry.external_attr >> 16) & 0o777
            if target != "win32-x64" and file == executable and not mode & stat.S_IXUSR:
                raise RuntimeError("VSIX lost the server's execute bit")
            content = archive.read(entry)
            if content != (native / "bin" / file).read_bytes():
                raise RuntimeError(f"Unexpected bytes in {file}")
            path = destination / file
            path.write_bytes(content)
            if target != "win32-x64":
                path.chmod(mode)


def package_vscode(native, platform, expected_version, dist, env):
    target, executable, library = PLATFORMS[platform]
    version = expected_version.split()[1]
    name = f"fluora-lsp-{target}-{version}.vsix"
    with tempfile.TemporaryDirectory(prefix="fluora-vsix-") as directory:
        work = Path(directory)
        extension = work / "extension"
        shutil.copytree(
            ROOT / "clients/vscode", extension,
            ignore=shutil.ignore_patterns("node_modules", "*.vsix", "server", "licenses", "tests"),
        )
        server = extension / "server"
        server.mkdir()
        for file in (executable, library):
            shutil.copy2(native / "bin" / file, server / file)
        shutil.copytree(native / "licenses", extension / "licenses")
        npm(["ci", "--omit=dev", "--no-audit", "--no-fund"], extension)
        npm(["run", "package", "--", "--target", target, "--out", name], extension)

        extracted = work / "пакет с пробелами"
        extracted.mkdir()
        vsix = extension / name
        verify_and_extract(vsix, extracted, target, version, executable, library, native)
        binary = extracted / executable
        actual = subprocess.check_output([str(binary), "--version"], env=env, cwd=work, text=True, timeout=15)
        if actual != expected_version:
            raise RuntimeError(f"Wrong packaged server version: {actual}")
        subprocess.run([str(binary), "--check-core"], env=env, cwd=work, check=True, timeout=15)
        subprocess.run([sys.executable, str(ROOT / "tests/stdio/lifecycleTest.py"), str(binary)],
                       env=env, cwd=work, check=True, timeout=90)
        destination = dist / name
        shutil.copy2(vsix, destination)

    digest = hashlib.sha256(destination.read_bytes()).hexdigest()
    destination.with_suffix(".vsix.sha256").write_text(f"{digest}  {name}\n", encoding="ascii")
    return destination
