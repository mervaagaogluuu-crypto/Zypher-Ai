#!/usr/bin/env python3
"""Fail-fast compatibility guard for release metadata drift in legacy CI contracts."""
from pathlib import Path
import re
import sys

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

version_code = require(r"versionCode\\s*=\\s*(\\d+)", GRADLE, "Gradle versionCode")
version_name = require(r'versionName\\s*=\\s*"([^"]+)"', GRADLE, "Gradle versionName")
core_version = require(r"CORE\\s+(0\\.\\d+)", MAIN, "visible Core version")
branch = require(r"feat/[^\\s,\\]]*core-\\d+[^\\s,\\]]*", WORKFLOW, "current release branch")

errors = []
if f"versionCode='{version_code}' versionName='{version_name}'" not in WORKFLOW:
    errors.append("workflow release metadata differs from Gradle")
if branch not in WORKFLOW:
    errors.append("current release branch is missing from workflow trigger list")

for test in sorted((ROOT / "tools").glob("test_*.py")):
    source = test.read_text(encoding="utf-8")
    for line_no, line in enumerate(source.splitlines(), 1):
        # Catch assertions that pin the UI to an obsolete Core label.
        for value in re.findall(r'["\']CORE\\s+(0\\.\\d+)["\']', line):
            if value != core_version:
                errors.append(f"{test.name}:{line_no}: stale UI Core assertion {value}; current is {core_version}")
        # Catch stale app release metadata copied into legacy contract tests.
        for value in re.findall(r"versionCode\\s*=\\s*(\\d+)", line):
            if value != version_code:
                errors.append(f"{test.name}:{line_no}: stale versionCode {value}; current is {version_code}")
        for value in re.findall(r'versionName\\s*=\\s*["\']([^"\']+)["\']', line):
            if value != version_name:
                errors.append(f"{test.name}:{line_no}: stale versionName {value}; current is {version_name}")

if errors:
    print("ZYPHER BUILD GUARD · COMPATIBILITY FAILURE")
    for error in errors:
        print("BLOCK · " + error)
    print("Fix the obsolete contract expectation; do not disable the test.")
    sys.exit(1)

print(f"ZYPHER BUILD GUARD PASS · app={version_name} ({version_code}) · UI Core={core_version} · branch={branch}")
print("Legacy contract scan: no stale release metadata or UI Core assertions.")
