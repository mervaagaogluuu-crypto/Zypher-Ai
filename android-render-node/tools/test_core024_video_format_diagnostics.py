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
    "Release metadata is validated by the central contract": "test_release_metadata_contract.py" in workflow,
    "local downloaded video is inspected before decoder support decision": service.index("inspectVideoTechnicalMetadata(downloaded, contentType)") < service.index("if (!isSupportedAndroidVideoContainer(detectedContainer, formatProbe))"),
    "container, MIME, size and file extension are recorded": all(token in service for token in ['"container"', '"declaredMime"', '"fileBytes"', '"extension"']),
    "video and audio track MIME types are enumerated": '"kind"' in service and "MediaFormat.KEY_MIME" in service and "extractor.trackCount" in service,
    "video dimensions, frame rate, bitrate and duration are extracted": all(token in service for token in ["MediaFormat.KEY_WIDTH", "MediaFormat.KEY_HEIGHT", "MediaFormat.KEY_FRAME_RATE", "MediaFormat.KEY_BIT_RATE", "MediaFormat.KEY_DURATION"]),
    "device decoder availability is inspected per video codec": "MediaCodecList(MediaCodecList.ALL_CODECS)" in service and "decoderAvailable" in service and "decoderNames" in service,
    "probe results and deduplicated history persist locally": "last_video_probe" in service and "video_format_inventory" in service and "for (index in 0 until previous.length())" in service and "while (next.length() > 100) next.remove(0)" in service,
    "unsupported containers are still recorded with a clear status": '"unsupported_container"' in service and "persistVideoFormatProbe(formatProbe" in service,
    "compact final report exposes a copyable per-video format inventory": "KOMPAKTEN ABSCHLUSSBERICHT ANZEIGEN / KOPIEREN" in main and "Bericht kopieren" in main and "video_format_summary" in main,
    "format details and last source diagnostics are visible in the compact report": "last_container" in main and "last_mime" in main and "Letzte Videoquelle:" in main,
    "CI executes this Core 0.24 contract": "test_core024_video_format_diagnostics.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.24 video format diagnostics contract failed: " + "; ".join(failed))
print(f"Core 0.24 video format diagnostics contract PASS · {len(checks)} checks")
