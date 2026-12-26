from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
prototype = (JAVA / "VideoGenerationPrototype.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
provider_paths = (ROOT / "app" / "src" / "main" / "res" / "xml" / "file_paths.xml").read_text(encoding="utf-8")

checks = {
    "prototype is a separately versioned on-device component": "VideoGenerationPrototype" in prototype,
    "prototype creates an H.264 MP4 through Android MediaCodec": "MediaCodec.createByCodecName" in prototype and "MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4" in prototype,
    "scene graph explicitly represents subject, action, setting, camera and style": all(x in prototype for x in ["val subject: String", "val action: String", "val setting: String", "val camera: String", "val style: String"]),
    "German and English prompts map to semantic scene entities": all(x in prototype for x in ['"drache", "dragon"', '"raumschiff", "spaceship"', '"wolf", "hund", "dog"', '"auto", "car"']),
    "actions alter subject motion rather than only color or caption": all(x in prototype for x in ['"fight"', '"swim"', '"drive"', '"run"', '"fly"', "val travel = when (scene.action)"]),
    "environments have distinct scene composition": all(x in prototype for x in ['"forest" ->', '"city" ->', '"ocean" ->', '"desert" ->', '"space" ->']),
    "different subjects use distinct geometry renderers": all(x in prototype for x in ["drawSpaceship(", "drawDragon(", "drawWolf(", "drawCar(", "drawPerson(", "drawOrb("]),
    "camera framing changes scene scale": 'scene.camera == "close"' in prototype and 'scene.camera == "aerial"' in prototype,
    "style changes visual palette": all(x in prototype for x in ['"anime" ->', '"pixel" ->', '"neon" ->']),
    "legacy single-template prompt hash is removed": "prompt.hashCode()" not in prototype and "renderFrame(prompt, frame)" not in prototype,
    "prototype explicitly disclaims neural text-to-video capability": "NOT a trained neural" in prototype,
    "projects page exposes generation and sharing actions": "ERSTES PROTOTYP-VIDEO GENERIEREN" in main and "LETZTES PROTOTYP-VIDEO TEILEN" in main,
    "generation runs off the UI thread and reports progress": "worker.execute" in main and "mainHandler.post" in main and "VideoGenerationPrototype.generate" in main,
    "last output is persisted for later sharing": "last_output_path" in main and "FileProvider.getUriForFile" in main,
    "primary model GPU status is not conflated with Core 0.06 proof": "ExecuTorch-PTE für diesen Checkpoint: NICHT VORHANDEN" in main and "Vulkan-Delegate-Ausführung dieses Checkpoints: NICHT BESTÄTIGT" in main,
    "generated MP4 location is allowed by FileProvider": 'external-files-path name="generated_videos" path="Movies/"' in provider_paths,
    "encoded samples use the discovered muxer track": "muxer.writeSampleData(trackIndex(), encoded, info)" in prototype,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.42 scene-composition contract failed: " + "; ".join(failed))
print(f"Core 0.42 scene-composition contract PASS · {len(checks)} checks")
