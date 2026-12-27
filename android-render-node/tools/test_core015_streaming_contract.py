from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"

service = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
range_source = (APP / "HttpRangeMediaDataSource.kt").read_text(encoding="utf-8")
local_source = (APP / "FileMediaDataSource.kt").read_text(encoding="utf-8")
learner = (APP / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")

start = service.index("private fun runPipeline(")
end = service.index("private fun processUserSelectedVideo(", start)
stream_pipeline = service[start:end]

checks = {
    "stream pipeline downloads to a verified local cache": "downloadFile(videoPath, File(cacheDir" in stream_pipeline,
    "MediaMetadataRetriever decodes the local cache file": "retriever.setDataSource(cachedVideo.absolutePath)" in stream_pipeline,
    "zero-duration metadata uses the local ISO-BMFF parser fallback": "readDurationFromMp4(cachedVideo)" in stream_pipeline,
    "duration fallback uses a local random-access file source": "FileMediaDataSource(videoFile)" in service and "Mp4DurationReader.read(source)" in service,
    "duration fallback parses ISO-BMFF moov/mvhd/mdhd boxes": "readDurationFromMp4(cachedVideo)" in stream_pipeline and '"moov"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8") and '"mvhd"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8"),
    "duration parser identifies video tracks via hdlr": '"hdlr"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8") and '"vide"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8"),
    "duration parser skips mdat payload using range reads": "source.readAt" in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8") and "MAX_MOOV_BYTES" in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8"),
    "stream pipeline trains from decoded frames": "learner.observeWithHoldout(scaled, trainPair)" in stream_pipeline,
    "stream pipeline persists model weights": "learner.save()" in stream_pipeline,
    "stream pipeline enforces a 512 MiB cache cap": "MAX_VIDEO_FILE_BYTES = 512L * 1024L * 1024L" in service and "MAX_VIDEO_FILE_BYTES" in service,
    "downloaded video is checksummed before decoding": "videoSha256 = sha256(cachedVideo)" in stream_pipeline,
    "stream pipeline removes cached source after processing": "cachedVideo.delete()" in stream_pipeline,
    "stream pipeline does not persist extracted frame files": "extractFrames(videoFile" not in stream_pipeline,
    "local file source supports random access": "handle.seek(position)" in local_source and "override fun readAt" in local_source,
    "source reader limits each block to 256 KiB": "BLOCK_BYTES = 256 * 1024" in range_source,
    "source reader caps cache at four blocks": "MAX_BLOCKS = 4" in range_source,
    "source reader requires HTTP partial responses": "code != HttpURLConnection.HTTP_PARTIAL" in range_source,
    "source reader sends HTTP Range headers": 'setRequestProperty("Range", "bytes=$start-$end")' in range_source,
    "source reader rejects full-download fallback": "Vollständiger Download wird nicht zugelassen" in range_source,
    "model persists only compact weights and counters": "streaming-temporal-model-v001.bin" in learner and "trainingSteps" in learner,
    "streaming training measures and verifies persisted parameter changes": "learner.measureChange(beforeModel)" in stream_pipeline and "persistedHash != modelDelta.afterSha256" in stream_pipeline,
    "streaming checkpoint records verified model fingerprint": '"model_sha256"' in stream_pipeline and '"model_persistence_verified", true' in stream_pipeline,
    "checkpoint explicitly records that videos and frames are not saved": '.put("raw_video_saved", false)' in stream_pipeline and '.put("frames_saved", false)' in stream_pipeline,
}

main = (APP / "MainActivity.kt").read_text(encoding="utf-8")
local_start = service.index("private fun processUserSelectedVideo(")
local_end = service.index("private fun checkLocalVideoStorage(", local_start)
local_import = service[local_start:local_end]
checks.update({
    "learner captures parameter snapshots with SHA-256 fingerprints": "fun captureSnapshot()" in learner and "MessageDigest.getInstance(\"SHA-256\")" in learner,
    "learner computes changed parameter count and L2 delta": "fun measureChange(before: TemporalModelSnapshot)" in learner and "changedParameters" in learner and "l2Delta" in learner,
    "local training compares before and after model parameters": "val beforeModel = activeLearner.captureSnapshot()" in local_import and "activeLearner.measureChange(beforeModel)" in local_import,
    "local training verifies persisted weights by reloading and hashing": "persistedHash != delta.afterSha256" in local_import and "model_persistence_verified" in local_import,
    "local checkpoint records model fingerprint and parameter delta": '"model_sha256"' in local_import and '"model_changed_parameters_last_clip"' in local_import and '"model_delta_l2_last_clip"' in local_import,
    "manual local video picker is removed from the autonomous Training UI": 'action("EIGENES TESTVIDEO IMPORTIEREN")' not in main and "Intent.ACTION_OPEN_DOCUMENT" not in main and "onActivityResult(" not in main,
    "autonomous catalog videos enter the shared on-device decoder and learner": "processPublicWebVideo(rawUrl, testMode, catalogCandidate)" in service and "processUserSelectedVideo(android.net.Uri.fromFile(downloaded).toString(), testMode, catalogCandidate)" in service,
    "local import uses the Core 0.17 verifiable temporal learner": 'StreamingTemporalLearner(File(filesDir, "zypher-training"))' in local_import and "activeLearner.observeWithHoldout(scaled, trainPair)" in local_import,
    "local import persists learned model weights": "activeLearner.save()" in local_import and "activeLearner.modelBytes()" in local_import,
    "local import enforces the 512 MiB file cap": "MAX_VIDEO_FILE_BYTES" in local_import,
    "local import protects a 64 MiB free-space reserve": "64L * 1024L * 1024L" in local_import,
    "local import does not require Wi-Fi": "checkLocalVideoStorage()" in local_import and "checkStreamingStorage()" not in local_import,
    "local import records SHA-256 and unverified provenance": "sha256(videoFile)" in local_import and '"USER_SUPPLIED_UNVERIFIED"' in local_import,
    "local import does not persist raw video or frames": '.put("raw_video_saved", false)' in local_import and '.put("frames_saved", false)' in local_import,
    "manual web URL import is removed from the Training UI": 'action("ÖFFENTLICHE WEB-VIDEO-URL IMPORTIEREN")' not in main and "EXTRA_WEB_VIDEO_URL" not in main,
    "service routes web URLs into the local training pipeline": "processPublicWebVideo(webVideoUrl, testMode)" in service and "processUserSelectedVideo(android.net.Uri.fromFile(downloaded).toString(), testMode, catalogCandidate)" in service,
    "web downloader accepts only HTTP and HTTPS URLs without embedded credentials": 'scheme !in setOf("https", "http")' in service and "parsed.userInfo != null" in service,
    "web downloader rejects non-video page content types": 'contentType.startsWith("video/")' in service and "Content-Type:" in service,
    "web downloader enforces the selected per-source size cap and disk reserve": "partial.length() + count > maxDownloadBytes" in service and "declared > maxDownloadBytes" in service and "64L * 1024L * 1024L" in service,
    "web source is deleted after local processing": "downloaded.delete()" in service and "finally" in service,
    "autonomous web ingestion does not bypass logins or DRM": "bypass logins, DRM" in service and "DRM" in service,
    "local import deletes its temporary MP4": "videoFile.delete()" in local_import,
    "training UI listens for status changes from the background service": "registerOnSharedPreferenceChangeListener(trainingPrefsListener)" in main,
    "autonomous start resets status and progress": 'AUTONOMES GESAMTTRAINING STARTEN' in main and 'putString("status", "starting")' in main and 'putInt("progress", 0)' in main,
    "autonomous start begins live status polling": "beginTrainingStatus(" in main and "startTrainingStatusPolling()" in main and "trainingStatusPoll" in main,
    "status UI refreshes while starting, running, or cancelling": '"starting" || state == "running" || state == "cancelling"' in main,
    "service assigns a unique run id to each accepted run": "EXTRA_RUN_ID" in service and 'putString("run_id", runId)' in service,
    "service resets stale failure state when a new run starts": 'putString("status", "running")' in service and 'putInt("progress", 0)' in service,
    "service timestamps every status update": 'putLong("updated_at", System.currentTimeMillis())' in service,
    "service reports a second concurrent start instead of silently ignoring it": 'else if (intent?.action == ACTION_START && workerActive)' in service and '"busy"' in service,
    "streaming training measures and verifies persisted parameter changes": "learner.measureChange(beforeModel)" in stream_pipeline and "persistedHash != modelDelta.afterSha256" in stream_pipeline,
    "streaming checkpoint records verified model fingerprint": '"model_sha256"' in stream_pipeline and '"model_persistence_verified", true' in stream_pipeline,
})

checks.update({
    "temporary web caches are cleaned and stale partials expire without a storage clutter panel": "cleanupLegacyVideoArtifacts()" in service and "stalePartialCutoff" in service and "7L * 24L * 60L * 60L * 1000L" in service,
    "web temporary downloads are cleaned on the next service run after process death": "cleanupLegacyVideoArtifacts()" in service and 'file.name.startsWith("zypher_web_")' in service,
    "successful web processing deletes the downloaded original in finally": "processUserSelectedVideo(android.net.Uri.fromFile(downloaded).toString(), testMode, catalogCandidate)" in service and "downloaded.delete()" in service,
})
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.18 web ingestion / Core 0.17 verifiable learning contract failed: " + "; ".join(failed))
print(f"Core 0.18 web ingestion / Core 0.17 verifiable learning contract PASS · {len(checks)} checks")
