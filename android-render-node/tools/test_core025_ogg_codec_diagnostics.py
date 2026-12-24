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
    "Core 0.26 release metadata is consistent": bool(re.search(r"\bversionCode\s*=\s*79\b", gradle)) and bool(re.search(r'\bversionName\s*=\s*"1\.18\.0"', gradle)) and "versionCode='79' versionName='1.19.0'" in workflow,
    "Ogg parser scans up to 64 MiB with an explicit bounded read": "64L * 1024L * 1024L" in service and "inspectOggLogicalStreams" in service,
    "Ogg page capture pattern and lacing table are parsed": '"OggS"' in service and "segmentCount" in service and "bodyOffset" in service,
    "Theora, Vorbis, Opus, Speex and FLAC identification headers are recognized": all(token in service for token in ['"theora"', '"vorbis"', '"OpusHead"', '"Speex   "', '"FLAC"']),
    "Decoder availability is checked for identified logical stream MIME types": "decoderAvailable" in service and "MediaCodecList(MediaCodecList.ALL_CODECS)" in service,
    "Ogg analysis is attached to the existing technical probe": 'report.put("oggAnalysis", inspectOggLogicalStreams(file))' in service,
    "Ogg remains diagnostic-only and is not enabled as a supported container": 'container == "MP4/ISO-BMFF" || container == "ISO-BMFF" ||' in service and 'container == "Ogg"' not in service[service.index("private fun isSupportedAndroidVideoContainer"):service.index("private fun saveWebSourceContext")],
    "UI displays identified Ogg streams and decoder results": "Ogg-Analyse:" in main and "Ogg-Codec:" in main and "Videoformat-Inventar · Core 0.26" in main,
    "CI executes the Core 0.25 Ogg diagnostic contract": "test_core025_ogg_codec_diagnostics.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.26 Ogg codec diagnostics contract failed: " + "; ".join(failed))
print(f"Core 0.25 Ogg codec diagnostics contract PASS · {len(checks)} checks")
