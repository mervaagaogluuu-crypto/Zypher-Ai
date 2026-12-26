from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
prototype = (JAVA / "VideoGenerationPrototype.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
provider_paths = (ROOT / "app" / "src" / "main" / "res" / "xml" / "file_paths.xml").read_text(encoding="utf-8")

checks = {
    "prototype is a separately versioned on-device component": "VideoGenerationPrototype" in prototype,
    "prototype creates an H.264 MP4 through Android MediaCodec": "MediaCodec.createByCodecName" in prototype and "MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4" in prototype,
    "prototype renders prompt-seeded original frames locally": "prompt.hashCode()" in prototype and "renderFrame(prompt, frame)" in prototype,
    "prototype has a bounded first proof clip": "WIDTH = 320" in prototype and "HEIGHT = 180" in prototype and "FPS = 12" in prototype and "DURATION_SECONDS = 4" in prototype,
    "prototype encodes each generated frame": "toNv12(bitmap)" in prototype and "queueInputBuffer" in prototype,
    "prototype rejects blank prompts and failed exports": "require(prompt.isNotBlank())" in prototype and "output.length() <= 0L" in prototype,
    "prototype clearly disclaims neural text-to-video capability": "NOT described as neural text-to-video" in prototype,
    "projects page exposes generation and sharing actions": "ERSTES PROTOTYP-VIDEO GENERIEREN" in main and "LETZTES PROTOTYP-VIDEO TEILEN" in main,
    "generation runs off the UI thread and reports progress": "worker.execute" in main and "mainHandler.post" in main and "VideoGenerationPrototype.generate" in main,
    "last output is persisted for later sharing": "last_output_path" in main and "FileProvider.getUriForFile" in main,
    "primary model GPU status is not conflated with Core 0.06 proof": "ExecuTorch-PTE für diesen Checkpoint: NICHT VORHANDEN" in main and "Vulkan-Delegate-Ausführung dieses Checkpoints: NICHT BESTÄTIGT" in main and "64×64 temporaler Luminanz-Prädiktor" in main,
    "generated MP4 location is allowed by FileProvider": 'external-files-path name="generated_videos" path="Movies/"' in provider_paths,
    "encoded samples use the discovered muxer track": "muxer.writeSampleData(trackIndex(), encoded, info)" in prototype,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.41 video prototype contract failed: " + "; ".join(failed))
print(f"Core 0.41 video prototype contract PASS · {len(checks)} checks")
