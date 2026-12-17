#!/usr/bin/env python3
"""Run the isolated Wave onboarding gate only against an offline named Wave AVD."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

p = argparse.ArgumentParser()
p.add_argument("--serial", required=True)
p.add_argument("--out", type=Path, required=True)
p.add_argument("--rounds", type=int, choices=(1, 2), default=2)
p.add_argument("--baseline", action="store_true", help="run only one geometry case")
a = p.parse_args()
if not re.fullmatch(r"emulator-\d{4,5}", a.serial):
    sys.exit("Only an explicit emulator serial is accepted")
root = Path(__file__).resolve().parents[1]
sdk = Path(os.environ.get("ANDROID_HOME", "~/Library/Android/sdk")).expanduser()
adb = [str(sdk / "platform-tools/adb"), "-s", a.serial]
pkg = "com.wave.music.synctest"
def shell(*args):
    return subprocess.check_output([*adb, *args], text=True, timeout=25).strip()
if shell("shell", "getprop", "ro.kernel.qemu") != "1":
    sys.exit("Not an emulator")
if not shell("emu", "avd", "name").splitlines()[0].strip().startswith("wave_"):
    sys.exit("Not an approved Wave AVD profile")
if shell("shell", "settings", "get", "global", "airplane_mode_on") != "1":
    sys.exit("Use a disposable offline Wave AVD")
app = root / "app/build/outputs/apk/debug/app-debug.apk"
tests = root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
aapt = sorted(sdk.glob("build-tools/*/aapt"))[-1]
app_badging = subprocess.check_output([str(aapt), "dump", "badging", str(app)], text=True)
test_manifest = subprocess.check_output([str(aapt), "dump", "xmltree", str(tests), "AndroidManifest.xml"], text=True)
if f"name='{pkg}'" not in app_badging.splitlines()[0] or not re.search(r'targetPackage.*"com\.wave\.music\.synctest"', test_manifest):
    sys.exit("Unexpected app or test target")
hashes = {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in (app, tests)}
a.out.mkdir(mode=0o700, parents=True, exist_ok=False)
for f in (app, tests):
    shell("install", "-r", str(f))
cases = "com.wave.music.OnboardingGateTest"
if a.baseline:
    cases += "#signedInWideLightGeometry"
results = []
for i in range(1, (1 if a.baseline else a.rounds) + 1):
    if any(hashlib.sha256(f.read_bytes()).hexdigest() != hashes[f.name] for f in (app, tests)):
        sys.exit("APK changed between rounds")
    run = subprocess.run([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", cases,
                          pkg + ".test/androidx.test.runner.AndroidJUnitRunner"], capture_output=True, text=True, timeout=210)
    (a.out / f"round-{i}.txt").write_text(run.stdout + run.stderr)
    ok = re.search(r"OK \((\d+) tests?\)", run.stdout)
    results.append({"round": i, "success": bool(ok and run.returncode == 0), "pass": int(ok[1]) if ok else 0})
    images = shell("shell", "run-as", pkg, "ls", "files/onboarding-gate").splitlines()
    for image in images:
        if re.fullmatch(r"[a-z0-9-]+\.png", image):
            data = subprocess.check_output([*adb, "exec-out", "run-as", pkg, "cat", "files/onboarding-gate/" + image], timeout=20)
            if data.startswith(b"\x89PNG"):
                (a.out / f"{i}-{image}").write_bytes(data)
    print("round", i, results[-1], flush=True)
    if not results[-1]["success"]:
        break
(a.out / "result.json").write_text(json.dumps({"apks": hashes, "rounds": results, "baseline": a.baseline}, indent=2) + "\n")
sys.exit(0 if all(x["success"] for x in results) else 1)
