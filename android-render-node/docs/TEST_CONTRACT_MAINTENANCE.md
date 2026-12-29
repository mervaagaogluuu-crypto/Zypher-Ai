# Zypher AI Test-Contract Maintenance

This checklist is mandatory for every Android/Core update before producing a release APK.

## Pre-build review

1. Read the current change scope and identify affected production code, UI, persisted report schemas, workflows, and device-facing behavior.
2. Enumerate every active CI test/contract from `.github/workflows/android-render-node.yml`, local composite actions, build guards, and Gradle unit-test tasks.
3. Review relevant historical contracts that are still used as compatibility or regression gates. Archived experiments and retired one-off gates must remain explicitly excluded unless deliberately reactivated.
4. Compare every relevant assertion with the current implementation and approved product behavior. Update obsolete assertions in the same change; do not weaken a test merely to make it pass.
5. Add or activate regression coverage for newly changed behavior, especially run-scoped provenance, report freshness, cleanup, crawler safety, UI separation, and model-training proof boundaries.
6. Run the affected Python contracts and executable JVM/Gradle tests before APK assembly. CI must run the same contracts from the branch being built.
7. Inspect the complete Actions result, including skipped jobs/steps, before treating the APK as buildable. Verify APK artifacts and metadata before sharing them.

## Contract quality rules

- Prefer behavior-level tests for URL policy, persistence, lifecycle, report isolation, and model updates over brittle copies of UI text.
- UI contracts should test the intended current interaction model. Retired labels, dialogs, and dashboard elements must not remain required by old tests.
- A contract must distinguish a real neural-weight update from metadata ingestion, inference, or diagnostic execution.
- A contract must not assert that a feature is supported when the runtime evidence only proves a narrower capability.
- Safety boundaries (public HTTPS, robots policy, SSRF protections, access-control boundaries, bounded reads, cleanup, and mobile-data consent) must remain covered.
- Keep historical source and experiment archives separate from active release gates; do not silently delete useful historical evidence.
- Never remove a failing assertion without replacing its intent with a current, meaningful assertion.

## Release gate

A release APK is eligible for device acceptance only after all active checks pass on the exact current commit, the signed APK artifact is present and verified, and its version/Core metadata match the source of truth. A CI pass is not device acceptance.
