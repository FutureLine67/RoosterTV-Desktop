"""No-media smoke test: start the packaged receiver, discover it, then stop it."""
from pathlib import Path
import json
import os
import subprocess
import tempfile
import threading
import time
import uuid

from zeroconf import ServiceBrowser, Zeroconf


def main():
    root = Path(__file__).resolve().parents[2]
    runtime = root / "build/native-receiver/cli-runtime"
    evidence = root / "build/native-receiver"
    name = "RoosterTV-Test-" + uuid.uuid4().hex[:8]
    seen = threading.Event()
    found = []
    lines = []
    env = dict(os.environ)
    env.update(PATH=str(runtime) + os.pathsep + env.get("PATH", ""),
               GST_PLUGIN_PATH=str(runtime / "lib/gstreamer-1.0"),
               GST_PLUGIN_SYSTEM_PATH="", GST_REGISTRY_FORK="no")
    zc = Zeroconf()

    def discovered(zeroconf, service_type, name, state_change):
        if "RoosterTV-Test-" not in name:
            return
        info = zeroconf.get_service_info(service_type, name, timeout=2000)
        if info:
            found.append({"name": name, "type": service_type, "port": info.port})
            seen.set()

    browser = ServiceBrowser(zc, "_airplay._tcp.local.", handlers=[discovered])
    with tempfile.TemporaryDirectory(prefix="receiver-smoke-", dir=evidence) as temporary:
        work = Path(temporary)
        config = work / "empty.conf"
        config.write_text("", encoding="ascii")
        env["GST_REGISTRY"] = str(work / "registry.bin")
        command = [str(runtime / "uxplay.exe"), "-rc", str(config), "-n", name,
                   "-nh", "-pin", "1234", "-reg", str(work / "clients"),
                   "-key", str(work / "receiver.pem")]
        process = subprocess.Popen(command, env=env, cwd=work, stdout=subprocess.PIPE,
                                   stderr=subprocess.STDOUT, text=True,
                                   encoding="utf-8", errors="replace",
                                   creationflags=subprocess.CREATE_NO_WINDOW)
        reader = threading.Thread(target=lambda: lines.extend(process.stdout.readlines()), daemon=True)
        reader.start()
        try:
            deadline = time.monotonic() + 20
            while time.monotonic() < deadline and process.poll() is None and not seen.is_set():
                seen.wait(0.25)
            result = {"discovered": seen.is_set(), "process_alive": process.poll() is None,
                      "services": found}
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=5)
            reader.join(timeout=2)
            browser.cancel()
            zc.close()
        result["stopped"] = process.poll() is not None
        (evidence / "receiver-smoke.log").write_text("".join(lines), encoding="utf-8")
        (evidence / "receiver-smoke.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
        print(json.dumps(result))
        return 0 if result["discovered"] and result["process_alive"] and result["stopped"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
