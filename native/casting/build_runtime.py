"""Build the host's self-contained native sender helper; no system Python at runtime."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import venv
import zipfile


def run(*args):
    subprocess.run([str(x) for x in args], check=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    source = Path(__file__).resolve().parent
    output = Path(args.output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    env = output / "venv"
    python = env / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    if not python.exists():
        venv.create(env, with_pip=True)
    run(python, "-m", "pip", "install", "--disable-pip-version-check", "-r", source / "requirements-lock.txt")
    run(python, "-m", "unittest", "discover", "-s", source, "-p", "test_*.py")
    run(python, "-m", "PyInstaller", "--noconfirm", "--clean", "--onedir",
        "--name", "rooster-cast", "--distpath", output / "dist", "--workpath", output / "pyinstaller",
        "--specpath", output, "--collect-all", "pyatv", "--collect-all", "pychromecast",
        "--collect-all", "zeroconf", "--copy-metadata", "pyatv", "--copy-metadata", "pychromecast",
        source / "bridge.py")
    runtime = output / "dist/rooster-cast"
    executable = runtime / ("rooster-cast.exe" if os.name == "nt" else "rooster-cast")
    smoke = subprocess.run([str(executable)], input='{"id":1,"action":"hello"}\n{"id":2,"action":"shutdown"}\n',
                           capture_output=True, text=True, timeout=30, check=True)
    hello = json.loads(smoke.stdout.splitlines()[0])
    if not hello.get("ok") or hello.get("protocolVersion") != 1:
        raise RuntimeError("Packaged native sender handshake failed")
    # Ship attribution and complete installed-package licensing material.
    licenses = runtime / "licenses"
    licenses.mkdir(exist_ok=True)
    site_packages = env / ("Lib/site-packages" if os.name == "nt" else f"lib/python{sys.version_info.major}.{sys.version_info.minor}/site-packages")
    for metadata in site_packages.glob("*.dist-info"):
        target = licenses / metadata.name
        for path in metadata.rglob("*"):
            if path.is_file() and (path.name == "METADATA" or any(word in path.name.lower() for word in ("license", "copying", "notice"))):
                destination = target / path.relative_to(metadata)
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, destination)
    shutil.copy2(source / "requirements.txt", runtime / "requirements.txt")
    shutil.copy2(source / "requirements-lock.txt", runtime / "requirements-lock.txt")
    python_license = Path(sys.base_prefix) / "LICENSE.txt"
    if not python_license.is_file():
        python_license = Path(sys.base_prefix) / "LICENSE"
    if python_license.is_file():
        shutil.copy2(python_license, licenses / "Python-LICENSE.txt")
    archive = output / "runtime.zip"
    temporary = output / "runtime.zip.part"
    with zipfile.ZipFile(temporary, "w", zipfile.ZIP_DEFLATED) as stream:
        for file in sorted(runtime.rglob("*")):
            if file.is_file():
                stream.write(file, file.relative_to(runtime).as_posix())
    os.replace(temporary, archive)
    print(f"Native sender runtime: {archive} ({archive.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
