from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
ledger = (APP / "TrainingStepLedger.kt").read_text(encoding="utf-8")
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")

# Lifetime total is read from the three existing authoritative on-device checkpoints.
for path in (
    "zypher-training/image-model/zypher-image-reconstruction-v001.bin",
    "zypher-research/model/research-feature-reconstruction-v001.bin",
    "zypher-training/streaming-temporal-model-v001.bin",
):
    assert path in ledger

# Counter reads are read-only and validate checkpoint identity/version before trusting the value.
assert "DataInputStream" in ledger
assert "input.readInt() == magic" in ledger
assert "input.readInt() == version" in ledger
assert "input.readLong()" in ledger
assert "checkpoint.delete()" not in ledger
assert "initialize()" not in ledger
assert "save(" not in ledger
assert "optimizerUpdates" not in ledger
assert "maxImageReportSteps" in ledger
assert "sumResearchReportDeltas" in ledger
assert "readVideoReportSteps" in ledger
assert 'zypher-training/image-learning-reports' in ledger
assert 'zypher-research/$folder' in ledger
assert 'streaming-checkpoint.json' in ledger
assert 'if (!imageFile.exists())' in ledger
assert 'if (!researchFile.exists())' in ledger
assert 'if (!videoFile.exists())' in ledger
assert "maxOf(it, imageHistory)" in ledger
assert "maxOf(it, researchHistory)" in ledger
assert "maxOf(it, videoHistory)" in ledger

# A missing model contributes zero; verified report history can recover counters, otherwise unreadable data stays unknown.
assert "if (!file.exists()) return 0L" in ledger
assert "val total: Long?" in ledger
assert "image != null && research != null && video != null" in ledger

# Header displays the total and refreshes it with the existing live status polling.
assert 'title("Training")' in activity
assert 'text("Lernschritte: werden geladen …"' in activity
assert "refreshLifetimeLearningSteps()" in activity
assert 'getLong("live_training_steps", 0L)' in activity
assert "maxOf(it, imageLiveSteps)" in activity
assert "researchBase + researchPrefs.getLong(\"training_steps_delta\"" in activity
assert 'getLong("live_video_training_steps", 0L)' in activity
research_service = (APP / "ResearchRunService.kt").read_text(encoding="utf-8")
video_service = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
assert 'putLong("training_steps_base", researchTrainingStepsBase)' in research_service
assert 'TrainingStepLedger.read(filesDir).research ?: -1L' in research_service
assert 'putLong("live_video_training_steps", activeLearner.trainingSteps)' in video_service
assert 'putLong("live_video_training_steps", learner.trainingSteps)' in video_service
assert 'String.format(Locale.GERMANY, "%,d", total)' in activity
assert '"Lernschritte: Datenprüfung"' in activity

print("Read-only lifetime training step ledger contract: PASS")
