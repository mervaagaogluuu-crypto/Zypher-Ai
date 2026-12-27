from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
night = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
unified = (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
research = (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8")
video = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
image = (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
manifest = (ROOT / "app" / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "night window uses Europe/Berlin": 'ZoneId.of("Europe/Berlin")' in night,
    "daily schedule starts at local midnight and finalizes after 06:00": "atStartOfDay(zone)" in night and "atTime(6, 5)" in night,
    "night run is default-on without a user activation switch": "NightRunCoordinator.schedule(this, startIfInWindow = true)" in main and "Autonomes Gesamttraining" in main,
    "manual and nightly runs use the same unified coordinator": "UnifiedAutonomousTrainingCoordinator.start(" in night and "nightRun = true" in night,
    "the coordinator starts research, image and video workers": "startForegroundService(videoIntent)" in unified and "startForegroundService(researchIntent)" in unified and "startForegroundService(imageIntent)" in unified,
    "video and research receive the shared duration and run ID": "EXTRA_RUN_DURATION_MS, safeDuration" in unified and "EXTRA_DURATION_MS, safeDuration" in unified and "EXTRA_RUN_ID, runId" in unified,
    "one shared media budget is enforced for image and video": "MAX_MEDIA_BYTES = 2L * 1024L * 1024L * 1024L" in unified and "consumeMediaBytes" in image and "consumeMediaBytes" in video,
    "nightly workers are marked as nightly": "EXTRA_NIGHT_RUN, nightRun" in unified and "currentNightRun" in video,
    "nightly video report is stored internally and not appended to manual report history": '"zypher-night-reports/internal"' in video and "autonomous_training_reports" in video,
    "research runs as a foreground service with stop control": "ResearchRunService" in manifest and "ACTION_STOP" in research and "startForeground" in research,
    "combined report includes research, image and video learning": '"videoLearning"' in night and '"publicAiResearch"' in night and '"imageLearning"' in night,
    "combined report includes actual processed frame counts": '"frames_processed"' in video and '"framesProcessed"' in night,
    "combined report includes the shared media budget": '"mediaBudget"' in night and "downloadedBytes" in night,
    "detailed per-video license and file provenance remains in the internal run report": '"video_file_bytes"' in video and '"license"' in video and '"video_sha256"' in video,
    "combined report records device, storage and checkpoint persistence": '"availableStorageBytes"' in night and '"videoModelWeightsSha256"' in night and '"thermalStatus"' in night,
    "partial combined report preserves live video progress and checkpoint state": '"runtimeStatus"' in night and '"progressPercent"' in night and '"trainingSteps"' in night,
    "combined night report uses a compact ten-point summary": '"summaryPoints"' in night and '"compact_ten_point"' in night and all(f'"point", {i}' in night for i in range(1, 11)),
    "partial/interrupted nightly work is labelled": '"partial_or_interrupted"' in night,
    "boot and app replacement restore the schedule": "BOOT_COMPLETED" in manifest and "MY_PACKAGE_REPLACED" in manifest and "NightRunBootReceiver" in manifest,
    "exact-alarm permission and exact scheduling are used when available": "SCHEDULE_EXACT_ALARM" in manifest and "setExactAndAllowWhileIdle" in night and "canScheduleExactAlarms" in night,
    "system permission prompt is not an app activation toggle": "ACTION_REQUEST_SCHEDULE_EXACT_ALARM" in main and "startIfInWindow = true" in main,
    "boot recovery schedules a deferred start instead of launching a foreground service directly": "System.currentTimeMillis() + 60_000L" in night and "if (startIfInWindow) start(context)" in night,
    "manual paired start exists and launches the unified workers": "fun startManual(context: Context)" in night and "UnifiedAutonomousTrainingCoordinator.start(" in night and "AutonomousImageTrainingService.ACTION_START" in unified,
    "manual paired start is bounded to six hours and does not mark reports as nightly": "6L * 60L * 60L * 1000L" in night and "manual-unified-" in night and "nightRun = false" in night,
    "manual paired start is available at any time while the nightly schedule remains intact": "fun startManual(context: Context, requestedDurationMs: Long, allowMobileData: Boolean" in night and "now.hour !in 0..5" in night and "atStartOfDay(zone)" in night and "runVideo = runVideo" in night and "runResearch = runResearch" in night and "runImages = runImages" in night,
    "mobile data requires explicit consent for all network workers": "allowMobileData = allowMobileData" in night and "EXTRA_ALLOW_MOBILE_DATA, allowMobileData" in unified and "networkAllowed(allowMobileData)" in research and "networkAllowed(allowMobile)" in image,
    "manual run duration is user selectable from five minutes to six hours": "selectedMinutes" in main and "selectedMinutes.toLong() * 60_000L" in main and "requestedDurationMs.coerceIn(5L * 60_000L" in night,
    "Android UI exposes confirmed independent video, research and image starts plus global stop": "AUTONOMES GESAMTTRAINING STARTEN" in main and "Jetzt starten" in main and "NightRunCoordinator.startManual(" in main and "runVideo = videoChoice.isChecked" in main and "runResearch = researchChoice.isChecked" in main and "runImages = imageChoice.isChecked" in main and "UnifiedAutonomousTrainingCoordinator.stop(this)" in main,
    "manual and nightly report separation is documented": "Manual runs keep their own reports" in night and "night-internal" in night and "night-internal" in research,
}

failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.39 unified run contract failed: " + "; ".join(failed))
print(f"Core 0.39 unified run contract PASS · {len(checks)} checks")
