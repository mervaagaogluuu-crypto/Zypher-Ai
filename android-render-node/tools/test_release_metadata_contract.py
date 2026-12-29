from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app"
MAIN = APP / "src" / "main" / "java" / "studio" / "zypher" / "rendernode" / "MainActivity.kt"
GRADLE = (APP / "build.gradle.kts").read_text(encoding="utf-8")
MAIN_SOURCE = MAIN.read_text(encoding="utf-8")
VIDEO_SOURCE = (APP / "src" / "main" / "java" / "studio" / "zypher" / "rendernode" / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
WORKFLOW = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

metadata = {}
for raw in (ROOT / "release.properties").read_text(encoding="utf-8").splitlines():
    line = raw.strip()
    if line and not line.startswith("#"):
        key, value = line.split("=", 1)
        metadata[key] = value

assert set(metadata) == {"APP_VERSION", "VERSION_CODE", "CORE_VERSION"}
assert re.fullmatch(r"\d+\.\d+\.\d+", metadata["APP_VERSION"])
assert metadata["VERSION_CODE"].isdigit()
assert re.fullmatch(r"0\.\d+", metadata["CORE_VERSION"])
assert "versionCode = zypherVersionCode" in GRADLE
assert "versionName = zypherAppVersion" in GRADLE
assert 'buildConfigField("String", "CORE_VERSION"' in GRADLE
assert "BuildConfig.CORE_VERSION" in MAIN_SOURCE
assert '"coreVersion", "0.06"' not in MAIN_SOURCE
assert "Core 0.06" not in MAIN_SOURCE
assert 'notification("Core ${BuildConfig.CORE_VERSION} wird vorbereitet"' in VIDEO_SOURCE
assert "Core 0.29" not in VIDEO_SOURCE and "Core 0.16" not in VIDEO_SOURCE and "Core 0.26" not in VIDEO_SOURCE
assert all(pattern in WORKFLOW for pattern in ["'feat/**'", "'feature/**'", "'fix/**'"])
assert "test_release_metadata_contract.py" in WORKFLOW
for retired_gate in ("test_core015_streaming_contract.py", "test_core019_web_catalog_contract.py", "test_core020_source_diagnostics_contract.py", "test_core021_model_proof_mobile_data_icon.py", "test_core026_ogg_full_scan_contract.py", "test_core027_native_theora_diagnostics.py", "test_core030_verified_learning_quality.py", "test_core031_video_format_report.py", "test_core037_independent_learning_validation.py", "test_core039_gpu_delegate_contract.py", "test_core039_night_run_contract.py", "test_learning_experiment_001.py", "test_learning_experiments_101_105.py", "test_core040_experiments_106_115.py"):
    assert retired_gate not in WORKFLOW, f"historical gate still active: {retired_gate}"
assert "VERSION_CODE=\"$(sed -n 's/^VERSION_CODE=//p' android-render-node/release.properties)\"" in WORKFLOW
assert "APP_VERSION=\"$(sed -n 's/^APP_VERSION=//p' android-render-node/release.properties)\"" in WORKFLOW

print("PASS · single release.properties source")
print(f"PASS · Gradle and visible UI derive from APP_VERSION={metadata['APP_VERSION']} / VERSION_CODE={metadata['VERSION_CODE']} / CORE_VERSION={metadata['CORE_VERSION']}")
print("PASS · CI uses release metadata dynamically for APK verification")
print("PASS · release branches use stable feat/**, feature/** and fix/** globs")
print("Zypher release metadata contract PASS · 4 groups")

assert 'getByName("release")' in GRADLE
assert 'signingConfig = signingConfigs.getByName("debug")' in GRADLE
assert "assembleRelease" in WORKFLOW
assert "zypher-render-node-release" in WORKFLOW
assert "app-release.apk" in WORKFLOW

print("PASS · signed sideloadable release variant uses the persistent update key")
