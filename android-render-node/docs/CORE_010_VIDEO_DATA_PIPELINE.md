# Zypher Core 0.10 — Video Data Pipeline

## Purpose
Core 0.10 replaces the old milestone-by-milestone training dashboard with one
video-first data pipeline. It downloads an approved dataset, validates rights
and provenance, deduplicates clips, probes technical metadata, and extracts
normalized frame sequences.

## Enabled starter source
- **Animation2Code** — public Hugging Face dataset, CC BY 4.0.
- 1,069 rendered web-animation examples; train split has 769 clips.
- Clips are about 2–8 seconds and include per-example creator URLs.
- This is web animation, not anime footage. It validates temporal ingestion
  and motion preprocessing, but does not satisfy the final anime fight-scene
  corpus requirement. Per-item attribution is retained.

## Anime source policy
Sakuga-42M (CC BY-NC-SA) and Re-Anime600 (non-commercial research terms with
underlying third-party rights not transferred) are listed as blocked research
candidates only. They are never downloaded by this pipeline. Add an anime
source only after commercial AI-training rights for the underlying footage
are explicitly cleared.

## Run
Install `huggingface_hub` and FFmpeg, then from the repository root:

```bash
python -m pip install huggingface_hub
python android-render-node/tools/prepare_zypher_video_data.py --source animation2code --split train
```

The pipeline writes frame sequences and a JSON manifest with SHA-256,
creator/source URLs, license, duration, dimensions, source frame rate, and
prepared frame counts. Validation and test splits remain separate.

## Model-training boundary
Core 0.10 prepares raw frame sequences only. It does not create latent tensors,
condition embeddings, model checkpoints, or rendered videos. Core 0.09's
trainer still requires latents and 256-wide Zypher-owned conditioning vectors.
A Zypher-owned video autoencoder and conditioning encoder are required before
real diffusion training can begin.

## Safety gates
- No source is downloaded unless AI-training and commercial-use permission
  are explicitly reviewed and allowed.
- Unknown, non-commercial, no-derivatives, or unverified third-party rights
  are rejected.
- Creator attribution and source/license provenance are retained.
- Source hashes deduplicate clips; train/validation/test splits stay separate.
