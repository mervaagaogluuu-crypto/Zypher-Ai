from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"

service = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
range_source = (APP / "HttpRangeMediaDataSource.kt").read_text(encoding="utf-8")
learner = (APP / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")

start = service.index("private fun runPipeline(")
end = service.index("private fun processUserSelectedVideo(", start)
stream_pipeline = service[start:end]

checks = {
    "stream pipeline uses Android MediaDataSource": "HttpRangeMediaDataSource(videoUrl)" in stream_pipeline,
    "stream pipeline gives MediaMetadataRetriever the range source": "retriever.setDataSource(dataSource)" in stream_pipeline,
    "zero-duration metadata uses ISO-BMFF parser fallback": "readDurationFromMp4(videoUrl)" in stream_pipeline,
    "duration fallback uses a separate bounded HTTP-range source": "HttpRangeMediaDataSource(videoUrl)" in service and "Mp4DurationReader.read(source)" in service,
    "duration fallback parses ISO-BMFF moov/mvhd/mdhd boxes": "readDurationFromMp4(videoUrl)" in stream_pipeline and '"moov"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8") and '"mvhd"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8"),
    "duration parser identifies video tracks via hdlr": '"hdlr"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8") and '"vide"' in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8"),
    "duration parser skips mdat payload using range reads": "source.readAt" in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8") and "MAX_MOOV_BYTES" in (APP / "Mp4DurationReader.kt").read_text(encoding="utf-8"),
    "stream pipeline trains from decoded frames": "learner.observe(scaled)" in stream_pipeline,
    "stream pipeline persists model weights": "learner.save()" in stream_pipeline,
    "stream pipeline does not download the full video": "downloadFile(videoPath" not in stream_pipeline,
    "stream pipeline does not persist extracted frame files": "extractFrames(videoFile" not in stream_pipeline,
    "source reader limits each block to 256 KiB": "BLOCK_BYTES = 256 * 1024" in range_source,
    "source reader caps cache at four blocks": "MAX_BLOCKS = 4" in range_source,
    "source reader requires HTTP partial responses": "code != HttpURLConnection.HTTP_PARTIAL" in range_source,
    "source reader sends HTTP Range headers": 'setRequestProperty("Range", "bytes=$start-$end")' in range_source,
    "source reader rejects full-download fallback": "Vollständiger Download wird nicht zugelassen" in range_source,
    "model persists only compact weights and counters": "streaming-temporal-model-v001.bin" in learner and "trainingSteps" in learner,
    "checkpoint explicitly records that videos and frames are not saved": '.put("raw_video_saved", false)' in stream_pipeline and '.put("frames_saved", false)' in stream_pipeline,
}

failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.15 streaming contract failed: " + "; ".join(failed))
print(f"Core 0.15 streaming contract PASS · {len(checks)} checks")
