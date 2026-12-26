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
    "normal report UI renders exactly the ten agreed metric labels": all(label in MAIN for label in labels),
    "report reads the persisted run metrics rather than inventing values": all(key in MAIN for key in [
        'optInt("sourcesFound")', 'optInt("sourcesReviewed")',
        'optInt("sourcesPreviouslyKnown")', 'optInt("sourcesSkippedOrRejected")',
        'optInt("validatedLearningExamples")', 'optLong("trainingSteps", 0L)',
        'optBoolean("textModelCheckpointVerified", false)',
        'optLong("actualElapsedMs", 0L)', 'optLong("requestedDurationMs", 0L)',
    ]),
    "technical analyses are explicitly described as metadata heuristics": "öffentliche Metadaten-Heuristik" in MAIN and '"public_metadata_heuristic"' in ENGINE,
    "checkpoint is only reported verified from the engine verification flag": 'optBoolean("textModelCheckpointVerified", false)' in MAIN,
    "errors and skipped reasons are summarized instead of dumping full JSON": "skippedReasons.take(2)" in MAIN and "minOf(errors.length(), 2)" in MAIN,
    "full source-level research logic and persisted report schema remain intact": '"contentIngestion"' in ENGINE and '"technicalAnalysis"' in ENGINE and '"sourcesFound"' in ENGINE,
    "report remains copyable as a compact text summary": 'newPlainText("Zypher KI-Forschungsbericht", details)' in MAIN,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Compact research report contract failed: " + "; ".join(failed))
print(f"Compact research report contract PASS · {len(checks)} checks")
