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

    # MainActivity currently exposes the unified scientific run report, not
    # the separate before/train/after holdout workflow. Verify only the UI
    # evidence it actually presents; the service/proof assertions above keep
    # the independent holdout implementation contract covered without
    # pretending that a dedicated holdout screen already exists.
    for token in (
        "Wissenschaftlicher Kurzbericht",
        "Holdout-Validierung:",
        "Parameteränderung letzter Clip:",
        "Checkpoint gespeichert/neugeladen:",
        "Generative Bild-/Videofähigkeit:",
        "nicht automatisch semantisches Verständnis oder generative Qualität",
    ):
        assert token in activity, f"Scientific report UI contract missing: {token}"
    print("Independent unseen-video baseline/train/after proof contract: PASS")


if __name__ == "__main__":
    main()
