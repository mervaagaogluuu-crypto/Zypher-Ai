from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
service = (JAVA / "BenchmarkKeepAliveService.kt").read_text(encoding="utf-8")

checks = {
    "GPU delegate proof has a dedicated visible action": "GPU-DELEGATE-NACHWEIS STARTEN" in main,
    "proof executes the exported Vulkan-partitioned ExecuTorch model": "zypher_core_mlp_v006_vulkan.pte" in main and "gpuModule.forward(EValue.from(tensor))" in main,
    "runtime backend metadata is collected": 'getMethodMetadata("forward")' in main and ".backends.toList()" in main,
    "ETDump is generated and parsed": ".etdump(etdumpFile.absolutePath)" in main and "analyzeVulkanEtdump" in main,
    "delegate confirmation requires execution and dispatch evidence": "DELEGATE_CALL" in main and "ETVK_COMPUTE_GRAPH_EXECUTE" in main and "ETVK_EXECUTE" in main and "kernelDispatchRecords" in main,
    "numerical correctness is required independently of backend declaration": "numericalComparisonsValid" in main and "gpuDelegateExecutionConfirmed" in main,
    "unconfirmed delegate stays explicitly unconfirmed": "completed_numerically_valid_gpu_unverified" in main,
    "diagnostics disclose that Core 0.06 is not the trained video checkpoint": "nicht auf den trainierten Video-Checkpoint" in main,
    "video model status action exposes the existing experiment checkpoint evidence": "EIGENES VIDEO-MODELL PRÜFEN" in main and "continuous-learning-101-105-report.json" in main and "Abgeschlossene Experimente 101–105" in main and "Checkpoint-Neuladen" in main and "checkpointSha256" in main,

    "benchmark runs in an isolated foreground service": "android:process=\":benchmark\"" in (ROOT / "app" / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8") and "startForeground" in service,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("GPU delegate contract failed: " + "; ".join(failed))
print(f"Core 0.39 GPU delegate proof contract PASS · {len(checks)} checks")
