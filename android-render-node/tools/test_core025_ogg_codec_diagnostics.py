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
    "Current 1.26.0 release metadata is consistent": bool(re.search(r"\bversionCode\s*=\s*87\b", gradle)) and bool(re.search(r'\bversionName\s*=\s*"1\.26\.0"', gradle)) and bool(re.search(r"""versionCode=['"]87['"]\s+versionName=['"]1.26.0['"]""", workflow)),
    "Ogg parser scans up to 64 MiB with an explicit bounded read": "64L * 1024L * 1024L" in service and "inspectOggLogicalStreams" in service,
    "Ogg page capture pattern and lacing table are parsed": '"OggS"' in service and "segmentCount" in service and "bodyOffset" in service,
    "Theora, Vorbis, Opus, Speex and FLAC identification headers are recognized": all(token in service for token in ['"theora"', '"vorbis"', '"OpusHead"', '"Speex   "', '"FLAC"']),
    "Decoder availability is checked for identified logical stream MIME types": "decoderAvailable" in service and "MediaCodecList(MediaCodecList.ALL_CODECS)" in service,
    "Ogg analysis is attached to the existing technical probe": 'val oggAnalysis = inspectOggLogicalStreams(file)' in service and 'report.put("oggAnalysis", oggAnalysis)' in service,
    "Ogg is enabled only with the native Theora decoder path": 'container == "Ogg"' in service[service.index("private fun isSupportedAndroidVideoContainer"):service.index("private fun saveWebSourceContext")] and "TheoraDecoder.decodeFrames" in service,
    "UI displays identified Ogg streams and decoder results": "Ogg-Analyse:" in main and "Ogg-Codec:" in main and "Videoformat-Inventar · Core 0.31" in main,
    "CI executes the Core 0.25 Ogg diagnostic contract": "test_core025_ogg_codec_diagnostics.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.27 Ogg codec diagnostics contract failed: " + "; ".join(failed))
print(f"Core 0.25 Ogg codec diagnostics contract PASS · {len(checks)} checks")
