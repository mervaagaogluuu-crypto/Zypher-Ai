from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app"
MAIN = APP / "src" / "main" / "java" / "studio" / "zypher" / "rendernode" / "MainActivity.kt"
GRADLE = (APP / "build.gradle.kts").read_text(encoding="utf-8")
MAIN_SOURCE = MAIN.read_text(encoding="utf-8")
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
assert all(pattern in WORKFLOW for pattern in ["'feat/**'", "'feature/**'", "'fix/**'"])
assert "test_release_metadata_contract.py" in WORKFLOW
assert "VERSION_CODE=\"$(sed -n 's/^VERSION_CODE=//p' android-render-node/release.properties)\"" in WORKFLOW
assert "APP_VERSION=\"$(sed -n 's/^APP_VERSION=//p' android-render-node/release.properties)\"" in WORKFLOW

print("PASS · single release.properties source")
print(f"PASS · Gradle and visible UI derive from APP_VERSION={metadata['APP_VERSION']} / VERSION_CODE={metadata['VERSION_CODE']} / CORE_VERSION={metadata['CORE_VERSION']}")
print("PASS · CI uses release metadata dynamically for APK verification")
print("PASS · release branches use stable feat/**, feature/** and fix/** globs")
print("Zypher release metadata contract PASS · 4 groups")
