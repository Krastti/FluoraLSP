"""Compile a GraalVM native preview and test it without any Java installation."""

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from package_release import launcher_command
from vscode_package import package_vscode


ROOT = Path(__file__).resolve().parents[1]
windows = sys.platform == "win32"


def main():
    platform = sys.argv[1]
    staging = ROOT / "staging/server"
    dist = ROOT / "native-dist"
    dist.mkdir(exist_ok=True)
    expected_version = subprocess.check_output(
        [*launcher_command(staging), "--version"], text=True
    )
    version_number = expected_version.split()[1]
    name = f"fluora-lsp-{version_number}-{platform}-native"
    jdk = Path(os.environ["JAVA_HOME"])
    jars = sorted((staging / "share/java").glob("*.jar"))
    if len(jars) != 3:
        raise RuntimeError("Expected server, binding, and Gson JARs")

    with tempfile.TemporaryDirectory(prefix="fluora-native-") as workdir:
        work = Path(workdir)
        payload = work / name
        bindir = payload / "bin"
        bindir.mkdir(parents=True)
        executable = "fluora-lsp.exe" if windows else "fluora-lsp"
        compiler = jdk / "bin" / ("native-image.cmd" if windows else "native-image")
        command = [
            str(compiler), "--no-fallback", "--parallelism=2", "-march=compatibility",
            "--enable-native-access=ALL-UNNAMED",
            f"-H:JNIConfigurationFiles={ROOT / 'tools/native-jni.json'}",
            "-cp", os.pathsep.join(map(str, jars)), "fluora.lsp.server.Main", "-o", "fluora-lsp"
        ]
        if windows:
            # GraalVM 25 loads JNI through LoadLibraryA; use a UTF-8 process code page
            # so that the packaged DLL also loads from non-ASCII installation paths
            manifest = ROOT / "tools/windows-native.manifest"
            command[1:1] = ["-H:NativeLinkerOption=/MANIFEST:EMBED",
                            f"-H:NativeLinkerOption=/MANIFESTINPUT:{manifest}"]
            cmd = Path(os.environ["SystemRoot"]) / "System32/cmd.exe"
            command = [str(cmd), "/d", "/c", "call", *command]
        subprocess.run(command, cwd=bindir, check=True)
        library_dir = staging / ("bin" if windows else "lib")
        (library,) = library_dir.glob("*fluora_lsp_jni.*")
        shutil.copyfile(library, bindir / library.name)
        editor = payload / "editors/neovim"
        shutil.copytree(ROOT / "clients/neovim", editor)
        instructions = editor / "README.md"
        text = instructions.read_text(encoding="utf-8")
        text = text.replace("установленный `fluora-lsp` и Java 17+", "распакованный нативный `fluora-lsp`")
        text = text.replace(
            "Установи сервер в `out/lsp` из корня Fluora-LSP. ",
            "Распакуй архив релиза целиком и используй запускатель из его папки `bin`. ",
        )
        text = text.replace("fluora-lsp.cmd", "fluora-lsp.exe").replace("запускателю `.cmd`", "запускателю `.exe`")
        instructions.write_text(text, encoding="utf-8")
        licenses = payload / "licenses"
        licenses.mkdir()
        shutil.copyfile(ROOT / "external/Fluora/LICENSE", licenses / "FluoraCore-MIT.txt")
        shutil.copyfile(ROOT / "tools/Gson-LICENSE.txt", licenses / "Gson-Apache-2.0.txt")
        if (jdk / "legal").is_dir():
            shutil.copytree(jdk / "legal", licenses / "GraalVM", dirs_exist_ok=True)
        for notice in ("LICENSE", "NOTICE"):
            if (jdk / notice).is_file():
                shutil.copyfile(jdk / notice, licenses / f"GraalVM-{notice}.txt")
        (payload / "README.md").write_text(
            "# Fluora LSP Native Preview\n\n"
            "Распакуй папку и передай редактору путь к файлу в bin. "
            "Оставь нативную библиотеку рядом с ним. Java ставить не нужно.\n",
            encoding="utf-8",
        )
        archive = Path(shutil.make_archive(str(dist / name), "zip" if windows else "gztar", work, name))
        extracted = work / "unpacked preview"
        shutil.unpack_archive(archive, extracted)
        binary = extracted / name / "bin" / executable
        env = os.environ.copy()
        env["JAVA_HOME"] = str(work / "missing-java")
        env["PATH"] = str(work / "no-system-tools")
        version = subprocess.check_output([str(binary), "--version"], env=env, text=True)
        print(version, end="")
        if version != expected_version:
            raise RuntimeError(f"Unexpected version: {version}")
        subprocess.run([str(binary), "--check-core"], env=env, check=True)
        subprocess.run([sys.executable, str(ROOT / "tests/stdio/lifecycleTest.py"), str(binary)],
                       env=env, check=True)
        for file in (extracted / name).rglob("*"):
            if file.suffix == ".jar" or file.name in {"java", "java.exe", "runtime"}:
                raise RuntimeError(f"Unexpected Java distribution file: {file}")
        package_vscode(extracted / name, platform, expected_version, dist, env)
    sha = hashlib.sha256(archive.read_bytes()).hexdigest()
    archive.with_name(archive.name + ".sha256").write_text(f"{sha}  {archive.name}\n", encoding="ascii")


if __name__ == "__main__":
    main()
