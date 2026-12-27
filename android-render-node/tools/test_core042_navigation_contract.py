from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
night = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")

checks = {
    "primary navigation has exactly Startseite Training and Rendern": 'val navLabels = listOf("Startseite", "Training", "Rendern")' in main,
    "home page is the general studio landing page": 'pages["Startseite"] = studioPage' in main and 'showPage("Startseite")' in main,
    "training page exposes per-video import and learning evidence from the durable checkpoint": "IMPORTIERTE VIDEOS & LERNERGEBNISSE ANZEIGEN" in main and "zypher-training/streaming-checkpoint.json" in main and "model_sha256_before" in main and "validation_loss_after" in main,
    "training page retains on-device learning controls": 'pages["Training"] = trainingPage' in main and "AUTONOMES WEB-TRAINING" in main,
    "model status remains accessible from training": 'MODELLSTATUS ANZEIGEN' in main,
    "model status exposes the Core 0.42 research text checkpoint": "FORSCHUNGS-TEXTMODELL · CORE 0.42" in main and "Checkpoint-SHA-256:" in main,
    "diagnostics and GPU validation remain under Training": "trainingContent.addView(child)" in main and "GPU-DELEGATE-NACHWEIS STARTEN" in main,
    "render page owns prompt-based local video generation": 'pages["Rendern"] = projectsPage' in main and "SZENENVIDEO GENERIEREN" in main,
    "render page accurately labels procedural scene composition": "prozedurale Szenenkomposition" in main and "kein trainierter neuronaler Text-zu-Video-Generator" in main,
    "nightly run is enabled by default without an activation switch": 'nightRunPrefs.edit().putBoolean("enabled", true).apply()' in main and 'getBoolean("enabled", true)' in night and "NACHTLAUF AKTIVIEREN" not in main and "NACHTLAUF AKTIV · DEAKTIVIEREN" not in main,
    "nightly schedule retains Europe/Berlin midnight to six window": 'ZoneId.of("Europe/Berlin")' in night and 'atTime(6, 0)' in night and 'atStartOfDay(zone)' in night,
    "legacy four-destination navigation is removed": 'listOf("Studio", "Training", "Render", "Projekte")' not in main,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.42 navigation contract failed: " + "; ".join(failed))
print(f"Core 0.42 navigation contract PASS · {len(checks)} checks")
