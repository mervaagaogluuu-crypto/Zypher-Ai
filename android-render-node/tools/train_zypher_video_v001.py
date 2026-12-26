"""Train ZypherVideoDiffusionV001 from scratch on prepared latent video clips.

Dataset .pt format:
  latents: float tensor [N, latent_channels, frames, height, width]
  conditions: float tensor [N, condition_width]
Conditions must be produced by a Zypher-owned encoder. This script never
downloads pretrained weights or silently substitutes an external model.
"""
from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

import torch
import torch.nn.functional as F
from torch.utils.data import DataLoader, TensorDataset

from zypher_video_model_v001 import ZypherVideoDiffusionV001


def parse_args():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset", required=True, help="Prepared .pt dataset")
    parser.add_argument("--output", default="zypher_video_v001_checkpoint.pt")
    parser.add_argument("--steps", type=int, default=1000)
    parser.add_argument("--batch-size", type=int, default=2)
    parser.add_argument("--learning-rate", type=float, default=1e-4)
    parser.add_argument("--seed", type=int, default=9041)
    parser.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    parser.add_argument("--smoke-test", action="store_true",
                        help="Use synthetic tensors only; does not train a useful generator")
    return parser.parse_args()


def main():
    args = parse_args()
    if args.steps < 1 or args.batch_size < 1:
        raise ValueError("steps and batch-size must be positive")
    random.seed(args.seed)
    torch.manual_seed(args.seed)
    device = torch.device(args.device)

    if args.smoke_test:
        latents = torch.randn(8, 4, 4, 16, 16)
        conditions = torch.randn(8, 256)
    else:
        payload = torch.load(args.dataset, map_location="cpu", weights_only=True)
        latents = payload["latents"].float()
        conditions = payload["conditions"].float()
    if latents.ndim != 5 or conditions.ndim != 2:
        raise ValueError("invalid dataset tensor ranks")
    if latents.shape[0] != conditions.shape[0] or latents.shape[0] == 0:
        raise ValueError("latents and conditions must have the same non-zero sample count")
    if latents.shape[1] != 4 or conditions.shape[1] != 256:
        raise ValueError("v0.1 expects 4 latent channels and 256-wide Zypher conditions")

    loader = DataLoader(TensorDataset(latents, conditions),
                        batch_size=min(args.batch_size, len(latents)), shuffle=True)
    model = ZypherVideoDiffusionV001().to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.learning_rate)
    parameter_count = sum(p.numel() for p in model.parameters())
    model.train()
    completed_steps = 0
    losses = []
    while completed_steps < args.steps:
        for clean, condition in loader:
            clean, condition = clean.to(device), condition.to(device)
            batch = clean.shape[0]
            timestep = torch.randint(0, 1000, (batch,), device=device).float()
            noise = torch.randn_like(clean)
            alpha = torch.cos((timestep.float() / 1000.0) * (torch.pi / 2)).square()
            alpha = alpha.clamp(1e-5, 1.0)[:, None, None, None, None]
            noisy = alpha.sqrt() * clean + (1.0 - alpha).sqrt() * noise
            prediction = model(noisy, timestep, condition)
            loss = F.mse_loss(prediction, noise)
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            losses.append(float(loss.detach().cpu()))
            completed_steps += 1
            if completed_steps >= args.steps:
                break

    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    checkpoint = {
        "model": "zypher-video-diffusion-v001",
        "architecture_version": "0.1",
        "trained_from_scratch": True,
        "smoke_test_only": bool(args.smoke_test),
        "training_steps": completed_steps,
        "parameter_count": parameter_count,
        "model_config": model.config,
        "model_state_dict": model.cpu().state_dict(),
        "optimizer_state_dict": optimizer.state_dict(),
        "seed": args.seed,
        "final_training_loss": losses[-1],
        "loss_history": losses,
    }
    torch.save(checkpoint, output)
    print(json.dumps({
        "checkpoint": str(output),
        "training_steps": completed_steps,
        "parameter_count": parameter_count,
        "smoke_test_only": bool(args.smoke_test),
        "final_training_loss": losses[-1],
        "status": "pipeline_smoke_test_passed_not_a_usable_generator" if args.smoke_test else "training_completed_requires_quality_and_validation_review",
    }, indent=2))


if __name__ == "__main__":
    main()
