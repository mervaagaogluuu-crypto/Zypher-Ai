from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAIN = (ROOT / "app/src/main/java/studio/zypher/rendernode/MainActivity.kt").read_text(encoding="utf-8")
ENGINE = (ROOT / "app/src/main/java/studio/zypher/rendernode/ResearchEngine.kt").read_text(encoding="utf-8")

labels = [
    "1. Quellen gefunden:",
    "2. Quellen geprüft:",
    "3. Bereits bekannte Quellen:",
    "4. Übersprungen / abgelehnt:",
    "5. Technische Analysen:",
    "6. Extrahierte Trainingsbeispiele:",
    "7. Trainingsschritte:",
    "8. Checkpoint gespeichert und verifiziert:",
    "9. Fehler:",
    "10. Laufzeit:",
]
checks = {
    "single combined report renders the ten agreed public-research metrics": all(label in MAIN for label in labels),
    "combined report also summarizes verified per-video learning evidence": all(key in MAIN for key in [
        'optJSONArray("records")', 'training_steps_after_clip', 'model_changed_parameters',
        'model_delta_l2', 'validation_loss_before', 'validation_loss_after',
        'model_persistence_verified',
    ]),
    "report reads persisted research metrics rather than inventing values": all(key in MAIN for key in [
        'optInt("sourcesFound", 0)', 'optInt("sourcesReviewed", 0)',
        'optInt("sourcesPreviouslyKnown", 0)', 'optInt("sourcesSkippedOrRejected", 0)',
        'optInt("validatedLearningExamples", 0)', 'optLong("trainingSteps", 0L)',
        'optBoolean("textModelCheckpointVerified", false)',
        'optLong("actualElapsedMs", 0L)', 'optLong("requestedDurationMs", 0L)',
    ]),
    "technical analyses are explicitly described as metadata heuristics": "öffentliche Metadaten-Heuristik" in MAIN and '"public_metadata_heuristic"' in ENGINE,
    "checkpoint is only reported verified from the engine verification flag": 'optBoolean("textModelCheckpointVerified", false)' in MAIN,
    "errors are summarized rather than dumping full JSON": "minOf(researchErrors.length(), 2)" in MAIN,
    "full source-level research logic and persisted report schema remain intact": '"contentIngestion"' in ENGINE and '"technicalAnalysis"' in ENGINE and '"sourcesFound"' in ENGINE,
    "one final report button copies the compact combined report": 'KOMPAKTEN ABSCHLUSSBERICHT ANZEIGEN / KOPIEREN' in MAIN and 'newPlainText("Zypher AI Abschlussbericht", report)' in MAIN,
    "standalone duplicate public-research controls are removed from the landing page": "ÖFFENTLICHE KI-FORSCHUNG STARTEN" not in MAIN and "LETZTEN FORSCHUNGSBERICHT ANZEIGEN" not in MAIN,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Compact combined research report contract failed: " + "; ".join(failed))
print(f"Compact combined research report contract PASS · {len(checks)} checks")
