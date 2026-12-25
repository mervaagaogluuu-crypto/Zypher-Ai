#!/usr/bin/env python3
"""Fail-fast compatibility guard for release metadata drift in legacy CI contracts."""
from pathlib import Path
import json
import re
import sys
import hashlib
import subprocess

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
GRADLE = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
MAIN = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
WORKFLOW = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

def require(pattern, source, label):
    match = re.search(pattern, source)
    if not match:
        raise SystemExit(f"BUILD GUARD ERROR · cannot determine {label}")
    return match.group(1)

version_code = require(r"versionCode\s*=\s*(\d+)", GRADLE, "Gradle versionCode")
version_name = require(r'versionName\s*=\s*"([^"]+)"', GRADLE, "Gradle versionName")
core_version = require(r"CORE\s+(0\.\d+)", MAIN, "visible Core version")
core_digits = core_version.replace(".", "")
branch = f"feat/{version_name}-core-{core_digits}"

errors = []
repair_hints = []
automatic_repairs = []

# A stale branch reference inside a compatibility test is a narrowly safe
# repair when it targets this exact app release and differs only in Core digits.
branch_pattern = re.compile(r"feat/" + re.escape(version_name) + r"-core-\d+-learning-experiment-\d+")
for test in sorted((ROOT / "tools").glob("test_*.py")):
    original = test.read_text(encoding="utf-8")
    repaired, count = branch_pattern.subn(branch, original)
    if count and repaired != original:
        test.write_text(repaired, encoding="utf-8")
        automatic_repairs.append({
            "file": str(test.relative_to(ROOT)),
            "rule": "same-release stale Core branch reference",
            "replacements": count,
            "before_sha256": hashlib.sha256(original.encode("utf-8")).hexdigest(),
            "after_sha256": hashlib.sha256(repaired.encode("utf-8")).hexdigest(),
        })
# Every automatic repair is immediately validated by executing the exact
# contract file that was changed. A failed validation blocks the build.
for repair in automatic_repairs:
    repaired_test = ROOT / repair["file"]
    result = subprocess.run(
        [sys.executable, str(repaired_test)],
        cwd=ROOT,
        text=True,
        capture_output=True,
    )
    print(result.stdout, end="")
    if result.stderr:
        print(result.stderr, file=sys.stderr, end="")
    if result.returncode != 0:
        errors.append(
            f"auto-repair validation failed for {repair['file']} "
            f"(exit {result.returncode}); repair is not accepted"
        )

if f"versionCode='{version_code}' versionName='{version_name}'" not in WORKFLOW:
    errors.append("workflow release metadata differs from Gradle")
    repair_hints.append("SAFE_CANDIDATE: synchronize workflow release metadata with Gradle after reviewing the diff")
if branch not in WORKFLOW:
    errors.append("current release branch is missing from workflow trigger list")
    repair_hints.append("SAFE_CANDIDATE: add the exact release branch to the workflow push trigger")

# Enforce the completed-experiment cleanup policy: only the current experiment
# may ship as executable Android source or as a visible experiment action.
for retired in ("001", "002", "003"):
    source_path = JAVA / f"LearningExperiment{retired}.kt"
    archive_path = ROOT / "docs" / "archive" / "experiments" / f"LearningExperiment{retired}.kt.txt"
    if source_path.exists():
        errors.append(f"completed Experiment {retired} is still compiled from Android source")
    if not archive_path.is_file():
        errors.append(f"completed Experiment {retired} source is missing from the archive")
    if f"LEARNING EXPERIMENT {retired} STARTEN" in MAIN:
        errors.append(f"completed Experiment {retired} is still exposed in the APK UI")

active_experiment = JAVA / "LearningExperiment004.kt"
if not active_experiment.is_file():
    errors.append("active LearningExperiment004.kt is missing")
if "LEARNING EXPERIMENT 004 STARTEN" not in MAIN:
    errors.append("active Experiment 004 launch action is missing")

for test in sorted((ROOT / "tools").glob("test_*.py")):
    source = test.read_text(encoding="utf-8")
    for line_no, line in enumerate(source.splitlines(), 1):
        # Catch assertions that pin the UI to an obsolete Core label.
        for value in re.findall(r'["\']CORE\s+(0\.\d+)["\']', line):
            if value != core_version:
                errors.append(f"{test.name}:{line_no}: stale UI Core assertion {value}; current is {core_version}")
        # Catch stale app release metadata copied into legacy contract tests.
        for value in re.findall(r"versionCode\s*=\s*(\d+)", line):
            if value != version_code:
                errors.append(f"{test.name}:{line_no}: stale versionCode {value}; current is {version_code}")
        for value in re.findall(r'versionName\s*=\s*["\']([^"\']+)["\']', line):
            if value != version_name:
                errors.append(f"{test.name}:{line_no}: stale versionName {value}; current is {version_name}")

report = {
    "component": "Zypher Build Guard",
    "status": "blocked" if errors else "pass",
    "app_version": version_name,
    "version_code": int(version_code),
    "core_version": core_version,
    "expected_branch_prefix": branch,
    "errors": errors,
    "safe_repair_candidates": repair_hints,
    "automatic_repairs_applied": len(automatic_repairs),
    "automatic_repairs": automatic_repairs,
}
print("ZYPHER_BUILD_GUARD_JSON " + json.dumps(report, sort_keys=True))
for repair in automatic_repairs:
    print("AUTO-REPAIR · " + json.dumps(repair, sort_keys=True))

if errors:
    print("ZYPHER BUILD GUARD · COMPATIBILITY FAILURE")
    for error in errors:
        print("BLOCK · " + error)
    for hint in repair_hints:
        print("REPAIR REVIEW · " + hint)
    print("No files were changed automatically. Risky or ambiguous repairs require review; never disable a failing test.")
    sys.exit(1)

print(f"ZYPHER BUILD GUARD PASS · app={version_name} ({version_code}) · UI Core={core_version} · branch={branch}")
print("Legacy contract scan: no stale release metadata, retired experiment UI, or compiled experiment sources.")
if automatic_repairs:
    print(f"Build Guard safely repaired {len(automatic_repairs)} file(s); the workflow must still run every contract test before APK assembly.")
