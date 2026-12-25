# Zypher Research Engine · Phase 1

Status: implementation baseline, not yet validated by an Android build or device run.

## Purpose

Add a native, on-device research catalog that discovers public technical work relevant to video generation. Phase 1 collects metadata from GitHub repository search and Hugging Face's public model catalog.

## Safety and scope

- Network access is restricted to HTTPS requests against `api.github.com` and `huggingface.co`.
- Requests have connection/read timeouts and a 1.5 MB response ceiling.
- The engine collects metadata only. It does not download model weights, source archives, datasets, or arbitrary files.
- It never executes repository code, model code, or remote scripts.
- Every candidate retains provider, identifier, canonical source URL, update time, popularity signal, summary, and declared license.
- A small explicit license allowlist is marked `APPROVED_FOR_REVIEW`. Missing, unknown, or non-allowlisted licenses are marked `REVIEW_REQUIRED`; this is not a legal determination or permission to reuse.
- Catalog records are written atomically to the app's private files directory at `zypher-research/research-catalog.json`.

## Phase 1 limitations

- Search ranking is provider-defined and is not a quality score.
- License metadata can be missing, incomplete, or inaccurate. Provenance and license verification remain required before any implementation or asset reuse.
- GitHub and Hugging Face are initial adapters, not exclusive research sources. Academic papers, documentation, additional model registries, and source-level architecture analysis are later phases.
- No UI control is exposed yet. The native engine is first compiled and contract-tested before it is wired into the public dashboard.
- The feature is not considered operational until CI compiles it and an Android device run confirms network, catalog persistence, and diagnostics.

## Next phases

1. Surface a user-started research scan with progress, cancel, and result counts.
2. Add academic paper and documentation metadata adapters.
3. Add structured architecture extraction: encoder/decoder, temporal attention, diffusion/flow matching, conditioning, motion/camera controls, and inference memory.
4. Add provenance, security review, and candidate comparison reports.
5. Turn selected hypotheses into isolated on-device experiments. Only independently validated improvements may be proposed for integration.
