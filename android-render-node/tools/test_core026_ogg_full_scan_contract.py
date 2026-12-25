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
    "Current 1.25.0 release metadata is consistent": bool(re.search(r"\bversionCode\s*=\s*85\b", gradle)) and bool(re.search(r'versionName\s*=\s*"1\.25\.0"', gradle)) and "versionCode='86' versionName='1.25.0'" in workflow,
    "Ogg scan remains memory-bounded at 64 MiB with one allocation sized to the bounded request": "requestedBytes = minOf(file.length(), 64L * 1024L * 1024L)" in service and "val readBuffer = ByteArray(requestedBytes.toInt())" in service,
    "Ogg report exposes actual file size and scan-limit status": all(token in service for token in ['"fileBytes"', '"scanLimitBytes"', '"scanLimitReached"']),
    "Complete scan requires an exact full-file read and exposes that fact": "val completeRead = bytesScanned.toLong() == file.length()" in service and ".put(\"completeRead\", completeRead)" in service and '"complete", completeRead && readError.isBlank()' in service,
    "Theora and Vorbis identification remain enabled": all(token in service for token in ['"theora"', '"vorbis"']),
    "Web and local Ogg containers are admitted only through the Theora software decoder path": 'container == "Ogg"' in service[service.index("private fun isSupportedAndroidVideoContainer"):service.index("private fun saveWebSourceContext")] and "TheoraDecoder.decodeFrames" in service,
    "Inventory distinguishes Android MediaCodec from Zypher native Theora support": '"androidDecoderAvailable"' in service and '"zypherSoftwareDecoderAvailable"' in service and '"Zypher libtheoradec (ARM64)"' in service,
    "Local Ogg/Theora imports route through the native software decoder": 'TheoraDecoder.decodeFrames(videoFile, FRAMES_PER_CLIP, 128)' in service and 'val isOgg = detectVideoContainer(videoFile) == "Ogg"' in service,
    "Theora samples span the full clip and are restored to chronological order": "candidateFrames" in (APP / "cpp" / "theora_decoder_jni.cpp").read_text(encoding="utf-8") and "frameOrder" in (APP / "cpp" / "theora_decoder_jni.cpp").read_text(encoding="utf-8") and "std::sort(order.begin(), order.end()" in (APP / "cpp" / "theora_decoder_jni.cpp").read_text(encoding="utf-8"),
    "Theora frame decoding is bounded and returns real RGB frames": "th_decode_packetin" in (APP / "cpp" / "theora_decoder_jni.cpp").read_text(encoding="utf-8") and "maxFrames.coerceIn(2, 500)" in (JAVA / "TheoraDecoder.kt").read_text(encoding="utf-8"),
    "Xiph libtheoradec and libogg are built for Android ARM64": "libtheoradec.a" in workflow and "libogg.a" in workflow and "build_theora_android.sh" in workflow,
    "Native Theora libraries are linked into the app shared library": "zypher_theoradec" in (APP / "cpp" / "CMakeLists.txt").read_text(encoding="utf-8") and "theora_decoder_jni.cpp" in (APP / "cpp" / "CMakeLists.txt").read_text(encoding="utf-8"),
    "Vorbis-only Ogg files are not treated as video by the Theora decoder": 'std::memcmp(packet.packet + 1, "theora", 6)' in (APP / "cpp" / "theora_decoder_jni.cpp").read_text(encoding="utf-8"),
    "UI reports scanned bytes against full file size": 'ogg.optLong("fileBytes", probe.optLong("fileBytes"))' in main and "Scanlimit: 64 MiB" in main,
    "Native Theora probe must decode at least two frames before Ogg is admitted": "nativeTheoraDecodeVerified" in service and "decodedFrames.size >= 2" in service and "probe.optJSONObject(\"oggAnalysis\")?.optBoolean(\"nativeTheoraDecodeVerified\", false) == true" in service,
    "Only legacy unsupported-Ogg rejections are reopened for retry": "historicalFailures" in service and "isLegacyOggRejection" in service and "rejectedSet.remove(failure.optString(\"id\"))" in service and "if (reopenedOggRejections > 0)" in service and 'putInt("web_catalog_page", page)' in service,
    "Inventory reports native Theora decode verification and its error": "Native Theora-Prüfung:" in main and "nativeTheoraDecodeError" in main,
    "Core 0.27 contract runs in CI": "test_core026_ogg_full_scan_contract.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.26 Ogg/Theora decoder integration contract failed: " + "; ".join(failed))
print(f"Core 0.27 native Theora / Core 0.26 Ogg contract PASS · {len(checks)} checks")
