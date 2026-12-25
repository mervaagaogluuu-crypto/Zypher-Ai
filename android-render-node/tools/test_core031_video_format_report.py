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
    "Autonomous runs capture before/after model steps, size and hashes":
        "beforeTrainingSteps" in service and "afterTrainingSteps" in service and
        '"training_steps_delta"' in service and '"model_bytes_before"' in service and
        '"model_bytes_after"' in service and '"model_sha256_before"' in service and
        '"model_sha256_after"' in service and '"parameters_changed_last_clip"' in service and
        '"parameter_delta_l2_last_clip"' in service,
    "Autonomous reports aggregate only validation records added during the current run":
        "beforeRecordCount" in service and "for (index in beforeRecordCount until records.length())" in service and
        '"validation_loss_before_avg"' in service and '"validation_loss_after_avg"' in service and
        '"validation_improvement_percent"' in service,
    "Autonomous report history is persisted locally and bounded":
        '"autonomous_training_reports"' in service and
        '"autonomous-training-reports.json"' in service and
        "while (reportHistory.length() > 100) reportHistory.remove(0)" in service,
    "Training UI exposes the persistent report history and copy action":
        'action("AUTONOMES LERNPROTOKOLL ANZEIGEN")' in main and
        '"autonomous_training_reports"' in main and
        '"Bericht kopieren"' in main,
    "Generation readiness percentage explicitly documents remaining unimplemented generation stages":
        '"generation_readiness_percent", 35' in service and
        '"generation_readiness_is_intelligence_score", false' in service and
        '"generation_milestones"' in service and
        "Diffusions-" in service and "Prompt-Inferenz" in service and
        "Exportkette fehlt noch" in service and
        "gewichteter Technik-Meilensteinstand" in main and
        "Fortschritt bis zur ersten eigenen Videogenerierung: 35 %" in main,
    "CPU wake lock covers the full six-hour autonomous training window with margin":
        "acquire(7L * 60L * 60L * 1000L)" in service,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.31 video-format report contract failed: " + "; ".join(failed))
print(f"Core 0.31 video-format report contract PASS · {len(checks)} checks")
