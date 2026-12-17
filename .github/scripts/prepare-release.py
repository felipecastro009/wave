"""Validate a Wave release and extract its versioned changelog entry."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys

NUMBER = r"(?:0|[1-9][0-9]*)"
TAG = re.compile(rf"v{NUMBER}\.{NUMBER}\.{NUMBER}(?:-(?:alpha|beta|rc)\.{NUMBER})?")


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def prepare(tag, output):
    require(TAG.fullmatch(tag), "Expected vX.Y.Z or vX.Y.Z-{alpha,beta,rc}.N")
    ref = "refs/tags/" + tag
    require(git("cat-file", "-t", ref) == "tag", "Use an annotated tag")
    commit = git("rev-parse", "HEAD")
    require(git("rev-parse", ref + "^{commit}") == commit, "Tag does not match HEAD")
    subprocess.run(["git", "merge-base", "--is-ancestor", commit, "origin/main"], check=True)

    config = Path("app/build.gradle.kts").read_text()
    version = tag[1:]
    require(re.search(rf'(?m)^\s*versionName\s*=\s*"{re.escape(version)}"\s*$', config), "versionName does not match tag")
    code = int(re.search(r"(?m)^\s*versionCode\s*=\s*(\d+)\s*$", config)[1])
    previous = [15]  # Last published Android versionCode before this workflow.
    for old in git("tag", "--merged", commit, "--list", "v*").splitlines():
        if old == tag or not TAG.fullmatch(old):
            continue
        old_config = git("show", f"refs/tags/{old}:app/build.gradle.kts")
        previous.extend(map(int, re.findall(r"(?m)^\s*versionCode\s*=\s*(\d+)", old_config)))
    require(code > max(previous), f"versionCode must exceed {max(previous)}")

    sections = re.split(r"(?m)^## ", Path("CHANGELOG.md").read_text())
    heading = re.compile(rf"\[{re.escape(tag)}\](?:\s+.*)?")
    entries = [s for s in sections if heading.fullmatch(s.partition("\n")[0])]
    require(len(entries) == 1, f"Expected one CHANGELOG section for [{tag}]")
    notes = entries[0].partition("\n")[2].strip()
    require(notes, "Empty release notes")
    (output / "notes.md").write_text(notes + "\n")
    with open(os.environ["GITHUB_OUTPUT"], "a") as stream:
        print(f"version={version}", f"code={code}", f"commit={commit}", sep="\n", file=stream)


def verify_build(tag, code):
    folder = Path("app/build/outputs/apk/release")
    data = json.loads((folder / "output-metadata.json").read_text())
    require(data["applicationId"] == "com.wave.music" and data["variantName"] == "release",
            "Expected com.wave.music release")
    apk, = data["elements"]
    require(apk["versionName"] == tag[1:] and apk["versionCode"] == int(code), "APK version mismatch")
    require(apk["outputFile"] == "app-release-unsigned.apk" and (folder / apk["outputFile"]).is_file(),
            "Expected one unsigned APK")
    flags = Path("app/build/generated/source/buildConfig/release/com/wave/music/BuildConfig.java").read_text()
    for flag in ("REAL_PLAYBACK = true;", "YTM_PILOT = true;", "DEBUG = false;"):
        require(flag in flags, f"Expected {flag}")


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare(sys.argv[2], Path(sys.argv[3]))
    elif sys.argv[1] == "verify":
        verify_build(sys.argv[2], sys.argv[3])
    else:
        raise SystemExit("Expected prepare or verify")
