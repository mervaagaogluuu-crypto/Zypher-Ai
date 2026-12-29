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

# A missing model contributes zero; an unreadable existing model makes the total visibly unknown.
assert "if (!file.exists()) return 0L" in ledger
assert "val total: Long?" in ledger
assert "image != null && research != null && video != null" in ledger

# Header displays the total and refreshes it with the existing live status polling.
assert 'title("Training")' in activity
assert 'text("Lernschritte: werden geladen …"' in activity
assert "refreshLifetimeLearningSteps()" in activity
assert 'getLong("live_training_steps", 0L)' in activity
assert "maxOf(it, imageLiveSteps)" in activity
assert 'String.format(Locale.GERMANY, "%,d", total)' in activity
assert '"Lernschritte: Datenprüfung"' in activity

print("Read-only lifetime training step ledger contract: PASS")
