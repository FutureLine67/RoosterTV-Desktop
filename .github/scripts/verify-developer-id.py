import os
from pathlib import Path
import plistlib
import subprocess
import sys

bundle = Path(sys.argv[1])
subprocess.run(["codesign", "--verify", "--deep", "--strict", str(bundle)], check=True)
signature = subprocess.check_output(
    ["codesign", "-d", "--verbose=4", str(bundle)], stderr=subprocess.STDOUT
).decode()
assert "Authority=Developer ID Application:" in signature
assert "TeamIdentifier=" + os.environ["TEAM"].strip() in signature
assert "(runtime)" in signature, "Hardened runtime is required"
info = plistlib.loads((bundle / "Contents/Info.plist").read_bytes())
assert info["CFBundleIdentifier"] == os.environ["APP_ID"]
assert info["CFBundleShortVersionString"] == os.environ["VERSION"]
assert str(info["CFBundleVersion"]) == os.environ["BUILD"]
signed = plistlib.loads(subprocess.check_output(
    ["codesign", "-d", "--entitlements", ":-", "--xml", str(bundle)], stderr=subprocess.DEVNULL
))
assert not signed.get("com.apple.security.get-task-allow")
assert not signed.get("get-task-allow")
assert not signed.get("com.apple.security.app-sandbox")
print("Verified full edition Developer ID signature, hardened runtime, identifier, and numeric version.")
