from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/studio/zypher/rendernode"
PROOF = JAVA / "ZypherTemporalHoldoutProof.kt"
SERVICE = JAVA / "OnDeviceVideoTrainingService.kt"
MAIN = JAVA / "MainActivity.kt"


def main():
    proof = PROOF.read_text(encoding="utf-8")
    service = SERVICE.read_text(encoding="utf-8")
    activity = MAIN.read_text(encoding="utf-8")

    for token in (
        "independent-holdout-proof",
        "independent_unseen_video_holdout",
        "trainingEligible",
        ".before.json",
        ".after.json",
        "Vorher-Baseline fehlt",
        "Modellhash ist unverändert",
        "assertTrainingAllowed",
        "darf nicht als Trainingsmaterial verwendet werden",
        "improvedVsBefore",
        "StandardCopyOption.ATOMIC_MOVE",
    ):
        assert token in proof, f"Holdout proof contract missing: {token}"

    for token in (
        "DATASET_ROLE_HOLDOUT_BEFORE",
        "DATASET_ROLE_HOLDOUT_AFTER",
        "val holdoutEvaluation =",
        "val trainPair = !holdoutEvaluation",
        "ZypherTemporalHoldoutProof.record(",
        "Video wurde nicht zum Training verwendet.",
    ):
        assert token in service, f"On-device holdout integration missing: {token}"

    # The Training screen intentionally stays minimal. Scientific and
    # holdout evidence is emitted by the video worker's run-scoped report
    # and shown through that worker's own JSON report dialog.
    for token in (
        'addTrainingTab("video", "Video lernen")',
        '"autonomous_training_latest_report"',
        'getString(reportKey, "")',
        "compactLearningReport(label, prefsName, raw.ifBlank { \"{}\" })",
        "setTextIsSelectable(true)",
        "android.text.util.Linkify.WEB_URLS",
    ):
        assert token in activity, f"Separate video report UI contract missing: {token}"

    # The old combined scientific dashboard must not return to Training.
    for retired in (
        "Wissenschaftlicher Kurzbericht",
        "Holdout-Validierung:",
        "Parameteränderung letzter Clip:",
        "Checkpoint gespeichert/neugeladen:",
    ):
        assert retired not in activity, f"Retired combined dashboard UI returned: {retired}"

    print("Independent unseen-video baseline/train/after proof contract: PASS")


if __name__ == "__main__":
    main()
