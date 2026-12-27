from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

checks = {
    "Release metadata is validated by the central contract": "test_release_metadata_contract.py" in workflow,
    "actual video container is detected from file signature": "detectVideoContainer(downloaded)" in service and 'ascii.startsWith("OggS")' in service and "EBML" in service and 'ascii.substring(4, 8) == "ftyp"' in service,
    "unsupported containers are rejected before the Android decoder": "isSupportedAndroidVideoContainer(detectedContainer, formatProbe)" in service and "Nicht unterstützter oder nicht erkannter Videocontainer" in service,
    "web source title and source page survive processing errors": "last_source_title" in service and "last_source_page" in service and "last_media_url" in service and "saveWebSourceContext" in service,
    "source URLs are displayed without query or fragment tokens": "safeDisplayUrl" in service and "parsed.path, null, null" in service,
    "one incompatible candidate does not abort the autonomous queue": "catch (error: Throwable)" in service and "Video übersprungen" in service and "web_catalog_failures" in service,
    "failure history is bounded": "while (failures.length() > 50) failures.remove(0)" in service,
    "per-candidate failures are visible in the source detail dialog": 'putString("last_error", lastFailure)' in service,
    "UI exposes source and failure diagnostics": "QUELLEN- & FEHLERDETAILS ANZEIGEN" in main and "Medienadresse:" in main and "Letzter Fehler:" in main,
    "autonomous-only training UI does not expose obsolete manual import controls": "AUTONOMES GESAMTTRAINING STARTEN" in main and "LOKALES VIDEO IMPORTIEREN" not in main and "VIDEO-URL IMPORTIEREN" not in main,
    "global stop control exists and is shown only while unified training is active": 'val stopTrainingButton = action("GESAMTTRAINING STOPPEN")' in main and ".apply { visibility = View.GONE }" in main and 'trainingStopButtonView?.visibility = if (state in setOf("starting", "running", "cancelling", "stopping")) View.VISIBLE else View.GONE' in main,
    "training UI reads the integrated Core release dynamically": "BuildConfig.CORE_VERSION" in main,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.20 source diagnostics contract failed: " + "; ".join(failed))
print(f"Core 0.20 source diagnostics contract PASS · {len(checks)} checks")
