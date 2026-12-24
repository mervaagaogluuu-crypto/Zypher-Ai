from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

checks = {
    "Core 0.26 version metadata is 1.19.0 / 79": bool(re.search(r"\\bversionCode\\s*=\\s*79\\b", gradle)) and bool(re.search(r'versionName\\s*=\\s*"1\\.19\\.0"', gradle)) and "versionCode='79' versionName='1.19.0'" in workflow,
    "Ogg scan remains memory-bounded at 64 MiB": "64L * 1024L * 1024L" in service and "var remaining = minOf(file.length()" in service,
    "Ogg report exposes actual file size and scan-limit status": all(token in service for ['"fileBytes"', '"scanLimitBytes"', '"scanLimitReached"']),
    "Complete scan requires the entire file to have been read": "bytesScanned.toLong() == file.length()" in service,
    "Theora and Vorbis identification remain enabled": all(token in service for ['"theora"', '"vorbis"']),
    "Ogg remains blocked from training until a decoder path is verified": 'container == "Ogg"' not in service[service.index("private fun isSupportedAndroidVideoContainer"):service.index("private fun saveWebSourceContext")],
    "UI reports scanned bytes against full file size": 'ogg.optLong("fileBytes")' in main and "Scanlimit: 64 MiB" in main,
    "Core 0.26 contract runs in CI": "test_core026_ogg_full_scan_contract.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.26 Ogg full-scan contract failed: " + "; ".join(failed))
print(f"Core 0.26 Ogg full-scan contract PASS · {len(checks)} checks")
