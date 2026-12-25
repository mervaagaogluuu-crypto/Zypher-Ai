from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
decoder = (JAVA / "TheoraDecoder.kt").read_text(encoding="utf-8")
native = (APP / "cpp" / "theora_decoder_jni.cpp").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

checks = {
    "Android release metadata is Zypher AI 1.24.0 / versionCode 85":
        bool(re.search(r"\bversionCode\s*=\s*85\b", gradle)) and
        bool(re.search(r'versionName\s*=\s*"1\.24\.0"', gradle)) and
        "versionCode='85' versionName='1.24.0'" in workflow,
    "Native Theora decoder requests granule positions and converts them to timestamps":
        "th_decode_packetin(stream->decoder, &packet, &granulePosition)" in native and
        "th_granule_time(stream->decoder, granulePosition)" in native,
    "Native Theora support is only confirmed after reading the complete file":
        "inputReachedEof" in native and "frames.size() < 2 || !inputReachedEof" in native,
    "Theora diagnostics retain a useful multi-frame sample instead of only two frames":
        "TheoraDecoder.decodeFrames(file, 24, 96)" in service,
    "Kotlin decoder derives a non-zero duration when native granule timing is missing":
        "latestTimestampUs + frameDurationUs" in decoder and "maxOf(nativeDurationUs, inferredDurationUs)" in decoder,
    "Autonomous run persists monotonic start and finish timestamps":
        '"run_started_elapsed_ms", SystemClock.elapsedRealtime()' in service and
        '"run_finished_elapsed_ms", SystemClock.elapsedRealtime()' in service,
    "Training dashboard displays a live elapsed-time counter":
        "trainingElapsedView" in main and "SystemClock.elapsedRealtime() - startedAt" in main and
        "formatElapsedTime(elapsedMs)" in main,
    "Native frame payload carries width, height, timestamp, frame rate and duration":
        "std::vector<uint8_t> payload(40 + rgb.size())" in native and
        "payload.data() + 32" in native and "payload.data() + 40" in native and "durationUs" in native,
    "Kotlin decoder parses the extended little-endian timing header":
        "ByteOrder.LITTLE_ENDIAN" in decoder and "val timestampUs = header.long" in decoder and
        "val durationUs = header.long" in decoder and "40 + width * height * 3" in decoder,
    "Theora frames expose timestamps and rational frame-rate metadata":
        "data class DecodedFrame" in decoder and "frameRateNumerator" in decoder and
        "frameRateDenominator" in decoder and "sourceWidth" in decoder,
    "Ogg training uses decoded frame timestamps and actual native duration":
        "theoraFrames.getOrNull(i)?.timestampUs" in service and
        "durationMs = firstFrame.durationUs / 1000L" in service and
        "activeLearner.observeWithHoldout(scaled, trainPair)" in service,
    "Ogg technical inventory stores native dimensions, duration and frame rate":
        "nativeTheoraDurationUs" in service and "nativeTheoraFrameRateNumerator" in service and
        "nativeTheoraFrameRate" in service,
    "Inventory records include content hash, source ID and media URL identity":
        '"contentSha256", contentSha256' in service and '"sourceId", sourceId' in service and
        '"mediaUrl", mediaUrl' in service and "legacySameSource" in service,
    "Inventory deduplicates legacy and current identities and remains bounded to 100":
        "seenInventoryKeys" in service and "if (!duplicate && seenInventoryKeys.add(oldIdentity)) next.put(old)" in service and "while (next.length() > 100) next.remove(0)" in service,
    "Inventory UI labels native Theora timing metadata and Core 0.30":
        "Native Theora-Metadaten:" in main and "Videoformat-Inventar · Core 0.31" in main,
    "Core 0.30 contract is executed by Android CI":
        "test_core028_theora_training_metadata.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.31 Theora sequence runtime contract failed: " + "; ".join(failed))
print(f"Core 0.28 Theora training metadata contract PASS · {len(checks)} checks")
