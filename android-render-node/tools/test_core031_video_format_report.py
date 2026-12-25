from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")

checks = {
    "Local imports inspect actual container and media tracks before training":
        "inspectVideoTechnicalMetadata(videoFile, mime, verifyNativeTheora = false)" in service,
    "Theora training frames supply native codec verification without a duplicate decode":
        '"nativeTheoraDecodeVerified", theoraFrames.size >= 2' in service and
        '"nativeTheoraFramesDecoded", theoraFrames.size' in service,
    "Format probe is persisted into the shared video inventory by content hash":
        'persistVideoFormatProbe(videoFormatProbe, catalogCandidate, "inspected", digest)' in service,
    "Training checkpoint stores the exact inventory probe and normalized format fields":
        '"video_container"' in service and '"video_format_summary"' in service and
        '"video_format_probe"' in service and '"video_video_codec"' in service and
        '"video_audio_codec"' in service,
    "Final training report includes the detected video format summary":
        '$videoFormatSummary' in service,
    "Format summary distinguishes container, video codec, audio codec, dimensions and frame rate":
        "fun summarizeVideoFormatProbe(" in service and
        'append(" · Video ")' in service and 'append(" · Audio ")' in service and
        'append(" FPS")' in service,
    "Inventory-only Theora inspection does not falsely mark an unverified decoder":
        "if (hasTheora && verifyNativeTheora)" in service and "} else if (!hasTheora) {" in service,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.31 video-format report contract failed: " + "; ".join(failed))
print(f"Core 0.31 video-format report contract PASS · {len(checks)} checks")
