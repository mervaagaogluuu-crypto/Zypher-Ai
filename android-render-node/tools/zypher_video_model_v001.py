"""Zypher's first independently defined video latent diffusion network.

This is architecture/training code, not a trained or production-ready generator.
Tensor layout: [batch, latent_channels, frames, height, width].
"""
from __future__ import annotations

import math
import torch
from torch import nn


class TimeEmbedding(nn.Module):
    def __init__(self, width: int):
        super().__init__()
        self.width = width
        self.projection = nn.Sequential(
            nn.Linear(width, width * 4),
            nn.SiLU(),
            nn.Linear(width * 4, width),
        )

    def forward(self, timesteps: torch.Tensor) -> torch.Tensor:
        half = self.width // 2
        scale = math.log(10000.0) / max(half - 1, 1)
        frequencies = torch.exp(torch.arange(half, device=timesteps.device) * -scale)
        angles = timesteps.float().unsqueeze(1) * frequencies.unsqueeze(0)
        embedding = torch.cat((angles.sin(), angles.cos()), dim=1)
        if embedding.shape[1] < self.width:
            embedding = torch.nn.functional.pad(embedding, (0, self.width - embedding.shape[1]))
        return self.projection(embedding)


class ConditionedVideoBlock(nn.Module):
    def __init__(self, channels: int, condition_width: int):
        super().__init__()
        self.norm1 = nn.GroupNorm(8, channels)
        self.conv1 = nn.Conv3d(channels, channels, 3, padding=1)
        self.norm2 = nn.GroupNorm(8, channels)
        self.conv2 = nn.Conv3d(channels, channels, 3, padding=1)
        self.condition = nn.Linear(condition_width, channels * 2)

    def forward(self, values: torch.Tensor, condition: torch.Tensor) -> torch.Tensor:
        scale, shift = self.condition(condition).chunk(2, dim=1)
        hidden = self.norm1(values)
        hidden = hidden * (1.0 + scale[:, :, None, None, None]) + shift[:, :, None, None, None]
        hidden = self.conv1(torch.nn.functional.silu(hidden))
        hidden = self.conv2(torch.nn.functional.silu(self.norm2(hidden)))
        return values + hidden * 0.1


class ZypherVideoDiffusionV001(nn.Module):
    """Small 3D latent denoiser with learned timestep and conditioning paths.

    Conditioning vectors are intended to come from a future Zypher-owned text
    encoder. No third-party model weights or pretrained components are used.
    """
    def __init__(
        self,
        latent_channels: int = 4,
        condition_width: int = 256,
        hidden_channels: int = 64,
        time_width: int = 128,
    ):
        super().__init__()
        if hidden_channels % 8:
            raise ValueError("hidden_channels must be divisible by 8")
        self.config = {
            "latent_channels": latent_channels,
            "condition_width": condition_width,
            "hidden_channels": hidden_channels,
            "time_width": time_width,
            "architecture": "3D-conv latent diffusion denoiser with timestep and condition modulation",
        }
        self.input = nn.Conv3d(latent_channels, hidden_channels, 3, padding=1)
        self.time_embedding = TimeEmbedding(time_width)
        self.condition_projection = nn.Sequential(
            nn.Linear(condition_width, time_width),
            nn.SiLU(),
            nn.Linear(time_width, time_width),
        )
        self.time_projection = nn.Linear(time_width, hidden_channels)
        self.blocks = nn.ModuleList([
            ConditionedVideoBlock(hidden_channels, time_width),
            ConditionedVideoBlock(hidden_channels, time_width),
            ConditionedVideoBlock(hidden_channels, time_width),
        ])
        self.output_norm = nn.GroupNorm(8, hidden_channels)
        self.output = nn.Conv3d(hidden_channels, latent_channels, 3, padding=1)

    def forward(
        self,
        noisy_video_latents: torch.Tensor,
        timesteps: torch.Tensor,
        condition: torch.Tensor,
    ) -> torch.Tensor:
        if noisy_video_latents.ndim != 5:
            raise ValueError("video latents must have shape [B,C,T,H,W]")
        if condition.ndim != 2 or condition.shape[0] != noisy_video_latents.shape[0]:
            raise ValueError("condition must have shape [B,condition_width]")
        combined = self.time_embedding(timesteps) + self.condition_projection(condition)
        hidden = self.input(noisy_video_latents)
        hidden = hidden + self.time_projection(combined)[:, :, None, None, None]
        for block in self.blocks:
            hidden = block(hidden, combined)
        return self.output(torch.nn.functional.silu(self.output_norm(hidden)))
