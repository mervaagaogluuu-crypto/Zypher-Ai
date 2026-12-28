#!/usr/bin/env python3
"""Release guard: validate one source of truth without editing files."""
from pathlib import Path
import json
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
TOOLS = ROOT / "tools"
PROPERTIES = ROOT / "release.properties"
GRADLE = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
MAIN = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
WORKFLOW = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

def read_properties(path):
    values = {}
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if "=" not in line:
            raise SystemExit(f"Invalid release metadata line: {raw}")
        key, value = line.split("=", 1)
        if key in values or not value.strip():
            raise SystemExit(f"Duplicate or empty release metadata key: {key}")
        values[key.strip()] = value.strip()
    required = {"APP_VERSION", "VERSION_CODE", "CORE_VERSION"}
    if set(values) != required:
        raise SystemExit(f"release.properties must contain exactly {sorted(required)}")
    if not values["VERSION_CODE"].isdigit():
        raise SystemExit("VERSION_CODE must be an integer")
    if not re.fullmatch(r"\d+\.\d+\.\d+", values["APP_VERSION"]):
        raise SystemExit("APP_VERSION must use semantic version format")
    if not re.fullmatch(r"0\.\d+", values["CORE_VERSION"]):
        raise SystemExit("CORE_VERSION must use 0.x format")
    return values

release = read_properties(PROPERTIES)
errors = []
if "rootProject.file(\"release.properties\")" not in GRADLE:
    errors.append("Gradle does not read the central release.properties file")
if "versionCode = zypherVersionCode" not in GRADLE or "versionName = zypherAppVersion" not in GRADLE:
    errors.append("Gradle versionCode/versionName are not sourced from release.properties")
if 'buildConfigField("String", "CORE_VERSION"' not in GRADLE:
    errors.append("Gradle does not generate BuildConfig.CORE_VERSION from central metadata")
if 'getByName("release")' not in GRADLE or 'signingConfig = signingConfigs.getByName("debug")' not in GRADLE:
    errors.append("Release APK is not configured with the persistent update signing key")
if "assembleRelease" not in WORKFLOW or "zypher-render-node-release" not in WORKFLOW:
    errors.append("Workflow does not build and upload the signed release APK")
if "BuildConfig.CORE_VERSION" not in MAIN:
    errors.append("The visible Core label is not sourced from BuildConfig.CORE_VERSION")
for pattern in ["'feat/**'", "'feature/**'", "'fix/**'"]:
    if pattern not in WORKFLOW:
        errors.append(f"Workflow push trigger is missing branch glob {pattern}")
if "test_release_metadata_contract.py" not in WORKFLOW:
    errors.append("Workflow does not execute the central release metadata contract")
for retired_gate in ("test_core015_streaming_contract.py", "test_core019_web_catalog_contract.py", "test_core020_source_diagnostics_contract.py", "test_core021_model_proof_mobile_data_icon.py", "test_core026_ogg_full_scan_contract.py", "test_core027_native_theora_diagnostics.py", "test_core030_verified_learning_quality.py", "test_core031_video_format_report.py", "test_learning_experiment_001.py", "test_learning_experiments_101_105.py", "test_core040_experiments_106_115.py"):
    if retired_gate in WORKFLOW:
        errors.append(f"historical release gate is still active: {retired_gate}")
if "VERSION_CODE=\"$(sed -n 's/^VERSION_CODE=//p' android-render-node/release.properties)\"" not in WORKFLOW:
    errors.append("APK package verification does not read VERSION_CODE dynamically")
if "APP_VERSION=\"$(sed -n 's/^APP_VERSION=//p' android-render-node/release.properties)\"" not in WORKFLOW:
    errors.append("APK package verification does not read APP_VERSION dynamically")

# Compatibility gates are defined by the previous published release and this update.
# Archived Core/experiment test files are retained but are not executed as release gates.
# Completed experiments 001–005 remain archived and excluded from the public APK.
for retired in ("001", "002", "003", "004", "005"):
    if (JAVA / f"LearningExperiment{retired}.kt").exists():
        errors.append(f"completed Experiment {retired} is still compiled from Android source")
    archive_suffix = ".kt.txt" if retired in ("001", "002", "003") else ".kt"
    if not (ROOT / "docs" / "archive" / "experiments" / f"LearningExperiment{retired}{archive_suffix}").is_file():
        errors.append(f"completed Experiment {retired} source is missing from the archive")
    if f"LEARNING EXPERIMENT {retired} STARTEN" in MAIN:
        errors.append(f"completed Experiment {retired} is still exposed in the APK UI")
# Completed 007–100 and Core 0.37 validation remain in the repository archive,
# but their one-off runners and validator classes are excluded from the public APK.
archived_challenge = ROOT / "docs" / "archive" / "experiments" / "ContinuousLearningChallenge007100.kt.txt"
archived_validator = ROOT / "docs" / "archive" / "experiments" / "IndependentLearningValidation.kt.txt"
archived_streaming_ui = ROOT / "docs" / "archive" / "experiments" / "StreamingLearningTestUi.kt.txt"
archived_completed_ui = ROOT / "docs" / "archive" / "experiments" / "CompletedChallengeAndValidationUi.kt.txt"
if not archived_challenge.is_file():
    errors.append("completed 007–100 challenge source is missing from the archive")
if not archived_validator.is_file():
    errors.append("Core 0.37 independent validator source is missing from the archive")
if not archived_streaming_ui.is_file():
    errors.append("retired streaming test UI source is missing from the archive")
if not archived_completed_ui.is_file():
    errors.append("completed 007–100/Core 0.37 UI source is missing from the archive")
if (JAVA / "ContinuousLearningChallenge.kt").exists():
    errors.append("completed 007–100 challenge is still compiled into the public APK")
if (JAVA / "IndependentLearningValidation.kt").exists():
    errors.append("completed Core 0.37 validator is still compiled into the public APK")
archived_101_105 = ROOT / "docs" / "archive" / "experiments" / "LearningExperiments101To105.kt.txt"
archived_101_105_ui = ROOT / "docs" / "archive" / "experiments" / "LearningExperiments101To105Ui.kt.txt"
if not archived_101_105.is_file():
    errors.append("completed Experiments 101–105 source is missing from the archive")
if not archived_101_105_ui.is_file():
    errors.append("completed Experiments 101–105 UI source is missing from the archive")
if (JAVA / "LearningExperiments101To105.kt").exists():
    errors.append("completed Experiments 101–105 runner is still compiled into the public APK")
if "EXPERIMENTE 101–105 STARTEN" in MAIN:
    errors.append("completed Experiments 101–105 runner is still exposed in the public APK")
if "continuous-learning-101-105-report.json" not in MAIN:
    errors.append("completed Experiments 101–105 report is no longer visible in model status")
if "CONTINUOUS LEARNING CHALLENGE 007–100 STARTEN" in MAIN:
    errors.append("completed 007–100 challenge is still exposed in the public APK")
if "UNABHÄNGIGE LERNVALIDIERUNG STARTEN" in MAIN:
    errors.append("completed Core 0.37 validation action is still exposed in the public APK")
if "STREAMING-LERNTEST STARTEN" in MAIN:
    errors.append("retired one-off streaming test is still exposed in the public APK")

report = {
    "component": "Zypher Build Guard",
    "status": "blocked" if errors else "pass",
    "release_metadata_source": str(PROPERTIES.relative_to(ROOT)),
    "app_version": release["APP_VERSION"],
    "version_code": int(release["VERSION_CODE"]),
    "core_version": release["CORE_VERSION"],
    "errors": errors,
}
print("ZYPHER_BUILD_GUARD_JSON " + json.dumps(report, sort_keys=True))
if errors:
    for error in errors:
        print("BLOCK · " + error)
    sys.exit(1)
print(f"ZYPHER BUILD GUARD PASS · app={release['APP_VERSION']} ({release['VERSION_CODE']}) · Core={release['CORE_VERSION']}")
print("Release metadata has one source of truth; historical tests are release-version agnostic.")
