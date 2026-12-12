"""Build and smoke-test a distributable archive from the CMake install tree."""

import hashlib
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile


ROOT = pathlib.Path(__file__).resolve().parents[1]


def launcher_command(installation):
    on_windows = sys.platform == "win32"
    launcher = installation / "bin" / ("fluora-lsp.cmd" if on_windows else "fluora-lsp")
    if on_windows:
        cmd = pathlib.Path(os.environ["SystemRoot"]) / "System32" / "cmd.exe"
        return [str(cmd), "/d", "/c", "call", str(launcher)]
    return [str(launcher)]


def install_runtime(payload):
    home = pathlib.Path(os.environ["JAVA_HOME"])
    tools = home / "bin"
    jars = sorted((payload / "share/java").glob("*.jar"))
    suffix = ".exe" if sys.platform == "win32" else ""
    modules = subprocess.check_output(
        [str(tools / f"jdeps{suffix}"), "--multi-release", "17",
         "--ignore-missing-deps", "--print-module-deps", *map(str, jars)],
        text=True,
    ).strip()
    if not modules or any(not part.startswith(("java.", "jdk.")) for part in modules.split(",")):
        raise RuntimeError(f"Unexpected runtime module list: {modules!r}")
    runtime = payload / "runtime"
    subprocess.run(
        [str(tools / f"jlink{suffix}"), "--add-modules", modules, "--strip-debug",
         "--no-header-files", "--no-man-pages", "--compress=zip-6", "--output", str(runtime)],
        check=True,
    )
    if not (runtime / "legal/java.base/LICENSE").is_file():
        raise RuntimeError("The runtime license is missing")


def no_system_java(work):
    env = os.environ.copy()
    env["JAVA_HOME"] = str(work / "missing-java")
    path = work / "path-without-java"
    path.mkdir()
    if sys.platform != "win32":
        (path / "dirname").symlink_to(shutil.which("dirname"))
    else:
        env["PATHEXT"] = ".EXE;.CMD"
    env["PATH"] = str(path)
    return env


def main():
    installation = pathlib.Path(sys.argv[1]).resolve()
    platform = sys.argv[2]
    version_output = subprocess.check_output(
        [*launcher_command(installation), "--version"], text=True
    )
    version = version_output.split()[1]
    name = f"fluora-lsp-{version}-{platform}-portable"
    dist = ROOT / "dist"
    dist.mkdir(exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="fluora-package-") as workdir:
        work = pathlib.Path(workdir)
        payload = work / name
        shutil.copytree(installation, payload)
        install_runtime(payload)
        shutil.copytree(ROOT / "clients/neovim", payload / "editors/neovim")
        licenses = payload / "licenses"
        licenses.mkdir()
        shutil.copyfile(ROOT / "external/Fluora/LICENSE", licenses / "FluoraCore-MIT.txt")
        shutil.copyfile(ROOT / "tools/Gson-LICENSE.txt", licenses / "Gson-Apache-2.0.txt")
        (licenses / "THIRD-PARTY.txt").write_text(
            "FluoraCore (MIT), Copyright (c) 2026 Krastti.\n"
            "Gson 2.14.0 (Apache License 2.0), Copyright 2008 Google LLC.\n"
            "https://github.com/google/gson\n"
            "Eclipse Temurin 21.0.13.1+2: see runtime/legal/ and the corresponding source in the release assets.\n"
            "https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.13.1%2B2\n",
            encoding="utf-8",
        )
        shutil.copyfile(ROOT / "tools/PACKAGE-README.md", payload / "README.md")
        archive_format = "zip" if sys.platform == "win32" else "gztar"
        archive = pathlib.Path(
            shutil.make_archive(str(dist / name), archive_format, work, name)
        )
        extracted = work / "unpacked server"
        shutil.unpack_archive(archive, extracted)
        command = launcher_command(extracted / name)
        env = no_system_java(work)
        assert subprocess.check_output([*command, "--version"], text=True, env=env) == version_output
        subprocess.run([*command, "--check-core"], check=True, env=env)
        subprocess.run(
            [sys.executable, str(ROOT / "tests/stdio/lifecycleTest.py"), *command],
            check=True, env=env,
        )

    sha = hashlib.sha256(archive.read_bytes()).hexdigest()
    archive.with_name(archive.name + ".sha256").write_text(
        f"{sha}  {archive.name}\n", encoding="ascii"
    )
    print(f"{archive.name}: {sha}")


if __name__ == "__main__":
    main()
