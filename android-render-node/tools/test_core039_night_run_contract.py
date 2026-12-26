from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
coordinator = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
research_service = (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8")
video_service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
manifest = (ROOT / "app" / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "night window uses Europe/Berlin": 'ZoneId.of("Europe/Berlin")' in coordinator,
    "daily schedule starts at local midnight and finalizes after 06:00": "atStartOfDay(zone)" in coordinator and "atTime(6, 5)" in coordinator,
    "night run is default-on without a user activation switch": "NightRunCoordinator.schedule(this, startIfInWindow = true)" in main and "NACHTLAUF" in main,
    "video learning and public research are launched in parallel": "startForegroundService(videoIntent)" in coordinator and "startForegroundService(researchIntent)" in coordinator,
    "video learning receives the shared remaining duration": "EXTRA_RUN_DURATION_MS, duration" in coordinator,
    "nightly video report is stored internally and not appended to manual report history": "EXTRA_NIGHT_RUN, true" in coordinator and "if (currentNightRun)" in video_service and '"zypher-night-reports/internal"' in video_service and "autonomous_training_reports" in video_service,

    "research runs as a foreground service with stop control": "ResearchRunService" in manifest and "ACTION_STOP" in research_service and "startForeground" in research_service,
    "nightly output is one combined report": '"combined_autonomous_night_run"' in coordinator and '"videoLearning"' in coordinator and '"publicAiResearch"' in coordinator,
    "combined report includes actual processed frame counts": '"frames_processed"' in video_service and '"framesProcessed"' in coordinator,
    "detailed per-video license and file provenance remains in the internal run report": '"video_file_bytes"' in video_service and '"license"' in video_service and '"video_sha256"' in video_service,

    "combined report records device, storage and checkpoint persistence": '"availableStorageBytes"' in coordinator and '"videoModelWeightsSha256"' in coordinator and '"thermalStatus"' in coordinator,
    "partial combined report preserves live video progress and checkpoint state": '"runtimeStatus"' in coordinator and '"progressPercent"' in coordinator and '"trainingSteps"' in coordinator,


    "combined night report uses a compact ten-point summary": '"summaryPoints"' in coordinator and '"compact_ten_point"' in coordinator and all(f'"point", {i}' in coordinator for i in range(1, 11)),
    "combined night report avoids embedding verbose raw per-run reports": '"latestRun"' not in coordinator and '"provenanceRecords"' not in coordinator,
    "combined summary includes research, video learning, model and checkpoint state": '"sourcesFound"' in coordinator and '"videosTrained"' in coordinator and '"trainingStepsDelta"' in coordinator and '"sha256"' in coordinator,
    "partial/interrupted nightly work is labelled": '"partial_or_interrupted"' in coordinator,
    "boot and app replacement restore the schedule": "BOOT_COMPLETED" in manifest and "MY_PACKAGE_REPLACED" in manifest and "NightRunBootReceiver" in manifest,
    "exact-alarm permission and exact scheduling are used when available": "SCHEDULE_EXACT_ALARM" in manifest and "setExactAndAllowWhileIdle" in coordinator and "canScheduleExactAlarms" in coordinator,
    "system permission prompt is not an app activation toggle": "ACTION_REQUEST_SCHEDULE_EXACT_ALARM" in main and "startIfInWindow = true" in main,
    "boot recovery schedules a deferred start instead of launching a foreground service directly": "System.currentTimeMillis() + 60_000L" in coordinator and "if (startIfInWindow) start(context)" in coordinator,


    "manual paired start exists and launches both services": "fun startManual(context: Context)" in coordinator and "startForegroundService(videoIntent)" in coordinator and "startForegroundService(researchIntent)" in coordinator,
    "manual paired start is bounded to six hours and does not mark reports as nightly": "6L * 60L * 60L * 1000L" in coordinator and "manual-pair-" in coordinator and "EXTRA_NIGHT_RUN, true" not in coordinator[coordinator.index("fun startManual(context: Context)"):coordinator.index("private fun scheduleAlarm")],
    "manual paired start avoids overlap with the scheduled 00:00-06:00 night window": "now.hour in 0..5" in coordinator and "untilMidnight" in coordinator and "atStartOfDay(zone)" in coordinator,
    "Android UI exposes a confirmed manual paired start": "NACHTLAUF MANUELL STARTEN" in main and "Jetzt starten" in main and "NightRunCoordinator.startManual(this)" in main,
    "manual and nightly report separation is documented": "Manual runs keep their own reports" in coordinator and "night-internal" in coordinator and "night-internal" in research_service,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Night-run contract failed: " + "; ".join(failed))
print(f"Core 0.39 nightly run contract PASS · {len(checks)} checks")
