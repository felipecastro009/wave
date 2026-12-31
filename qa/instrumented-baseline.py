#!/usr/bin/env python3
"""Compare an instrumented run against the frozen known-red list, or rewrite it.

The instrumented suite is not green in any build profile, and docs/PROJECT.md says which profile
turns which class red and why. A documented red is not the same as a controlled one: without a
baseline, a new failure lands next to twenty-four old ones and reads as noise. This script keeps
the count from growing silently.

Usage, after a connected run of one profile:

    ./gradlew :app:connectedDebugAndroidTest -PwaveSyncTest=true
    python3 qa/instrumented-baseline.py --profile default

    WAVE_REAL_PLAYBACK=1 ./gradlew :app:connectedDebugAndroidTest -PwaveSyncTest=true
    python3 qa/instrumented-baseline.py --profile real

Exit code 0 means no class failed a test that the baseline does not already name, and no test was
skipped beyond the structural ones. It does not mean the profile is green — read the summary.

The skipped count matters here: the suite's only motion measurement turns into a skip when the
device refuses to report its animator scale (`Animators.enabled`), and a missing proof that reads as
green is worse than a red one.
"""
import argparse
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument("--profile", required=True, choices=("default", "real"),
                    help="build profile the run used; each one has its own known-red list")
parser.add_argument("--results", type=Path,
                    default=Path("app/build/outputs/androidTest-results/connected"),
                    help="directory the connected run wrote its JUnit XML into")
parser.add_argument("--baseline", type=Path, default=Path("qa/instrumented-baseline.json"))
parser.add_argument("--update", action="store_true",
                    help="rewrite this profile's entry from the run instead of comparing")
args = parser.parse_args()

root = Path(__file__).resolve().parents[1]


def from_root(path):
    return path if path.is_absolute() else root / path


results = from_root(args.results)
baseline_path = from_root(args.baseline)

files = sorted(results.rglob("*.xml")) if results.is_dir() else []
if not files:
    sys.exit(f"no JUnit XML under {results}; run connectedDebugAndroidTest first")

red = {}
total = 0
skipped = 0
for path in files:
    try:
        tree = ET.parse(path)
    except ET.ParseError:
        continue
    for case in tree.iter("testcase"):
        total += 1
        if case.find("skipped") is not None:
            skipped += 1
            continue
        if case.find("failure") is None and case.find("error") is None:
            continue
        cls = case.get("classname", "").split(".")[-1]
        red.setdefault(cls, []).append(case.get("name", "?"))

red = {cls: sorted(names) for cls, names in sorted(red.items())}
failures = sum(len(names) for names in red.values())
print(f"{args.profile}: {total} tests, {skipped} skipped, {failures} red in {len(red)} classes")

if args.update:
    baseline = {}
    if baseline_path.is_file():
        baseline = json.loads(baseline_path.read_text(encoding="utf-8"))
    baseline[args.profile] = {"tests": total, "skipped": skipped, "red": red}
    baseline_path.write_text(json.dumps(baseline, indent=2, ensure_ascii=False) + "\n",
                             encoding="utf-8")
    print(f"baseline rewritten: {baseline_path}")
    raise SystemExit(0)

if not baseline_path.is_file():
    sys.exit(f"no baseline at {baseline_path}; create one with --update")

entry = json.loads(baseline_path.read_text(encoding="utf-8")).get(args.profile)
if entry is None:
    sys.exit(f"the baseline has no entry for profile {args.profile}; add one with --update")

known = entry["red"]
baseline_skipped = entry["skipped"]
# A class filter or a single-module run produces a subset, and a subset can never fail this check:
# every class the baseline names is simply absent. Comparing it would answer "no new red" about a
# run that measured almost nothing.
if total < entry["tests"]:
    sys.exit(f"{total} tests is a subset of the {entry['tests']} the baseline covers; "
             f"run the whole profile instead of a class filter")
if skipped > baseline_skipped:
    print(f"SKIPPED {skipped} tests, the baseline allows {baseline_skipped}: a proof went missing")

new = {}
for cls, names in red.items():
    unfamiliar = [name for name in names if name not in known.get(cls, [])]
    if unfamiliar:
        new[cls] = unfamiliar
fixed = {cls: [name for name in names if name not in red.get(cls, [])]
         for cls, names in known.items()}
fixed = {cls: names for cls, names in fixed.items() if names}

for cls, names in new.items():
    print(f"NEW RED {cls}: {', '.join(names)}")
for cls, names in fixed.items():
    print(f"no longer red, tighten the baseline: {cls}: {', '.join(names)}")

if new or skipped > baseline_skipped:
    sys.exit(1)
print("no new red")
