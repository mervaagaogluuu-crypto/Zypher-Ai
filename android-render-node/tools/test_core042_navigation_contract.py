from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
night = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
video_service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
research_service = (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8")

checks = {
    "primary navigation has exactly Startseite Training and Rendern": 'val navLabels = listOf("Startseite", "Training", "Rendern")' in main,
    "home page is the general studio landing page": 'pages["Startseite"] = studioPage' in main and 'showPage("Startseite")' in main,
    "training page offers one autonomous combined start action": 'AUTONOMES GESAMTTRAINING STARTEN' in main,
    "combined start launches autonomous video learning and public AI research": "EXTRA_AUTONOMOUS_CATALOG, true" in main and "ResearchRunService.ACTION_START" in main,
    "manual URL and unknown test-video imports are absent": all(label not in main for label in (
        "ÖFFENTLICHE WEB-VIDEO-URL IMPORTIEREN",
        "EIGENES TESTVIDEO IMPORTIEREN",
        "WEITERE IMPORTOPTIONEN ANZEIGEN",
    )) and "ACTION_OPEN_DOCUMENT" not in main and "trainingVideoRequestCode" not in main,
    "duplicate standalone research and legacy model-status controls are removed": "ÖFFENTLICHE KI-FORSCHUNG STARTEN" not in main and "LETZTEN FORSCHUNGSBERICHT ANZEIGEN" not in main and "MODELLSTATUS ANZEIGEN" not in main,
    "old experiment 106-115 launch controls are absent from Training": "EXPERIMENTE 106–115 STARTEN" not in main and "EXPERIMENT-LAUF ABBRECHEN" not in main,
    "training page exposes one combined stop action for both workers": 'GESAMTTRAINING STOPPEN' in main and "OnDeviceVideoTrainingService.ACTION_STOP" in main and "ResearchRunService.ACTION_STOP" in main,
    "stop immediately freezes elapsed time and resets progress": 'putBoolean("stop_requested", true)' in main and 'putLong("run_finished_elapsed_ms", SystemClock.elapsedRealtime())' in main and "val isActive = !stopRequested && (videoActive || researchActive)" in main,
    "video worker preserves the frozen stop timestamp while exiting": 'if (prefs.getBoolean("stop_requested", false)) 0 else progress' in video_service and '!prefs.getBoolean("stop_requested", false)' in video_service,
    "new manual or nightly video run clears the previous stop latch": '.putBoolean("stop_requested", false)' in video_service,
    "training page exposes a compact copyable final report": "KOMPAKTEN ABSCHLUSSBERICHT ANZEIGEN / KOPIEREN" in main and "Bericht kopieren" in main,
    "final report distinguishes image learning from verified video and text learning": "BILDERTRAINING" in main and "nicht implementiert/nicht nachgewiesen" in main and "model_persistence_verified" in main,
    "video stop interrupts the worker and resets stopped progress": "workerThread?.interrupt()" in video_service and '0, "paused"' in video_service,
    "research stop stores a partial report and resets stopped progress": "wasStopped" in research_service and "if (wasStopped) 0 else 100" in research_service,
    "training storage policy retains checkpoints but cleans completed media and expires stale partials": (
        "raw_video_saved" in video_service and "frames_saved" in video_service and
        "cleanupLegacyVideoArtifacts" in video_service and "stalePartialCutoff" in video_service and
        "7L * 24L * 60L * 60L * 1000L" in video_service
    ),
    "render page owns prompt-based local video generation": 'pages["Rendern"] = projectsPage' in main and "SZENENVIDEO GENERIEREN" in main,
    "render page accurately labels procedural scene composition": "prozedurale Szenenkomposition" in main and "kein trainierter neuronaler Text-zu-Video-Generator" in main,
    "nightly run remains enabled by default without a manual activation switch": 'getBoolean("enabled", true)' in night and "NACHTLAUF AKTIVIEREN" not in main and "NACHTLAUF AKTIV · DEAKTIVIEREN" not in main,
    "nightly schedule retains Europe/Berlin midnight to six window": 'ZoneId.of("Europe/Berlin")' in night and "atStartOfDay(zone)" in night and "atTime(6, 0)" in night,
    "legacy four-destination navigation is removed": 'listOf("Studio", "Training", "Render", "Projekte")' not in main,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.42 autonomous-training contract failed: " + "; ".join(failed))
print(f"Core 0.42 autonomous-training contract PASS · {len(checks)} checks")
