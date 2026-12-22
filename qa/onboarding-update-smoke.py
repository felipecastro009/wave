#!/usr/bin/env python3
"""Verify the prior isolated private APK updates in place and remembers anonymous onboarding."""
import argparse, os, pathlib, re, subprocess, time
from xml.etree import ElementTree as E
p = argparse.ArgumentParser()
p.add_argument("--serial", required=True)
p.add_argument("--old", required=True)
p.add_argument("--new", required=True)
p.add_argument("--from-code", type=int, default=21)
p.add_argument("--to-code", type=int, default=22)
a = p.parse_args()
assert re.fullmatch(r"emulator-\d{4,5}", a.serial)
sdk = pathlib.Path(os.environ.get("ANDROID_HOME", "~/Library/Android/sdk")).expanduser()
adb = [str(sdk / "platform-tools/adb"), "-s", a.serial]
pkg = "com.wave.music.rcintegrated"
def cmd(*args):
    return subprocess.check_output([*adb, *args], text=True, timeout=30).strip()
assert cmd("shell", "getprop", "ro.kernel.qemu") == "1"
assert cmd("emu", "avd", "name").splitlines()[0].strip().startswith("wave_")
assert cmd("shell", "settings", "get", "global", "airplane_mode_on") == "1"
def data():
    dump = cmd("shell", "dumpsys", "package", pkg)
    return {key:re.search(fr"\b{key}=([^\r\n]+)", dump)[1].split()[0] if key != "firstInstallTime" else
            re.search(fr"\b{key}=([^\r\n]+)",dump)[1].strip()
            for key in ("versionCode", "userId", "firstInstallTime")}
def launch():
    assert "Status: ok" in cmd("shell", "am", "start", "-W", "-n", pkg+"/com.wave.music.MainActivity")
    time.sleep(2)
def hierarchy():
    raw=cmd("exec-out","uiautomator","dump","/dev/tty")
    return list(E.fromstring(raw[raw.index("<?xml"):raw.rindex("</hierarchy>")+12]).iter("node"))
def onboarding_nodes():
    return [n for n in hierarchy() if n.get("package") == pkg]
assert "Success" in cmd("install", a.old)
old=data()
assert old["versionCode"] == str(a.from_code) and a.to_code > a.from_code
launch()
skip = next(n for n in onboarding_nodes() if n.get("text") in {"Skip","Pular"})
x1,y1,x2,y2=map(int,re.findall(r"\d+",skip.get("bounds")))
cmd("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
time.sleep(2)
assert not any(n.get("text") in {"Skip","Pular"} for n in onboarding_nodes())
cmd("shell","am","force-stop",pkg)
assert "Success" in cmd("install","-r",a.new)
new=data()
assert new["versionCode"] == str(a.to_code)
assert old["firstInstallTime"] == new["firstInstallTime"] and old["userId"] == new["userId"]
launch()
nodes=onboarding_nodes()
assert nodes and not any(n.get("text") in {"Skip","Pular","Music, front and center.","Música em primeiro plano."} for n in nodes)
print(f"PASS code {a.from_code} to {a.to_code} in-place, package UID/first install preserved, onboarding completion retained offline.")
