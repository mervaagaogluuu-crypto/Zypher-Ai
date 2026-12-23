# Zypher generator model package contract (Core 0.08)

This contract prepares a local ExecuTorch package envelope for either an image or video model. It does not provide model weights, training, task preprocessing, inference orchestration, decoding, or a finished generator.

## Required asset

Place a UTF-8 manifest at `app/src/main/assets/zypher_generator_model.json`. Referenced model artifacts must be packaged as Android assets and their SHA-256 values must match exactly.

## Manifest example

```json
{
  "schemaVersion": 1,
  "modelId": "publisher/model-version",
  "task": "image",
  "trained": true,
  "runtime": "executorch-1.5.1",
  "minimumAvailableRamBytes": 4294967296,
  "license": {
    "identifier": "LICENSE-ID",
    "reviewed": true,
    "localUseAllowed": true
  },
  "artifacts": {
    "cpu": {
      "asset": "generator_cpu.pte",
      "sha256": "REPLACE_WITH_64_CHARACTER_SHA256"
    },
    "vulkan": {
      "asset": "generator_vulkan.pte",
      "sha256": "REPLACE_WITH_64_CHARACTER_SHA256"
    }
  }
}
```

The example is a schema illustration, not a usable model package. Placeholder hashes fail validation. A real package must use an actually trained model and exact artifact digests.

## Validation gates

1. Schema version, task, model identity, trained declaration and runtime version are checked.
2. A license record must be explicitly reviewed and permit local use.
3. The declared minimum available RAM and device low-memory/thermal guards are enforced.
4. CPU and Vulkan artifacts are independently opened and SHA-256 verified.
5. Vulkan is selected only when both hardware support and a verified Vulkan artifact exist. Otherwise a verified CPU artifact may be selected.
6. Package validity is reported separately from generator readiness. A task-specific implementation must still prove preprocessing, model execution, output decoding, cancellation, memory bounds and a valid end-to-end artifact before generation can be enabled.

## Safety and product constraints

- No remote paid fallback is permitted.
- Never mark an untrained validation network as a generator.
- Do not bundle weights until model provenance, exact version, license and redistribution rights have been reviewed.
- A manifest alone never enables the Generate action.
