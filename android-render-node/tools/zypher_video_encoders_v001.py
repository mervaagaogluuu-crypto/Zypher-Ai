"""Zypher-owned first-pass video latent and text conditioning encoders.

These are newly initialized components. They do not load external checkpoints.
Video tensors use [B,C,T,H,W]; token IDs use [B,L] with 0 reserved for padding.
"""
from __future__ import annotations

import torch
from torch import nn


class ZypherVideoEncoderV001(nn.Module):
    """Spatial/temporal 3D convolutional encoder producing Gaussian latents."""

    def __init__(self, in_channels: int = 3, latent_channels: int = 4,
                 hidden_channels: int = 32):
        super().__init__()
        self.config = {
            "architecture": "3D-convolutional diagonal-Gaussian video encoder",
            "in_channels": in_channels,
            "latent_channels": latent_channels,
            "hidden_channels": hidden_channels,
            "temporal_downsample": 2,
            "spatial_downsample": 8,
        }
        self.features = nn.Sequential(
            nn.Conv3d(in_channels, hidden_channels, 3, padding=1),
            nn.GroupNorm(8, hidden_channels), nn.SiLU(),
            nn.Conv3d(hidden_channels, hidden_channels, (1, 4, 4), stride=(1, 2, 2), padding=(0, 1, 1)),
            nn.GroupNorm(8, hidden_channels), nn.SiLU(),
            nn.Conv3d(hidden_channels, hidden_channels * 2, 4, stride=2, padding=1),
            nn.GroupNorm(8, hidden_channels * 2), nn.SiLU(),
            nn.Conv3d(hidden_channels * 2, hidden_channels * 2, 3, padding=1),
            nn.SiLU(),
        )
        self.to_statistics = nn.Conv3d(hidden_channels * 2, latent_channels * 2, 1)

    def forward(self, video: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor]:
        if video.ndim != 5 or video.shape[1] != self.config["in_channels"]:
            raise ValueError("video must have shape [B,3,T,H,W]")
        if min(video.shape[2:]) < 8:
            raise ValueError("video dimensions T, H and W must each be at least 8")
        mean, log_variance = self.to_statistics(self.features(video)).chunk(2, dim=1)
        return mean, log_variance.clamp(-20.0, 10.0)

    @staticmethod
    def sample(mean: torch.Tensor, log_variance: torch.Tensor,
               generator: torch.Generator | None = None) -> torch.Tensor:
        noise = torch.randn(mean.shape, dtype=mean.dtype, device=mean.device,
                            generator=generator)
        return mean + torch.exp(0.5 * log_variance) * noise


class ZypherVideoDecoderV001(nn.Module):
    """Mirrored 3D-convolutional decoder for preview reconstruction."""

    def __init__(self, latent_channels: int = 4, out_channels: int = 3,
                 hidden_channels: int = 32):
        super().__init__()
        self.config = {
            "architecture": "3D-convolutional video latent decoder",
            "latent_channels": latent_channels,
            "out_channels": out_channels,
            "hidden_channels": hidden_channels,
            "temporal_upsample": 2,
            "spatial_upsample": 8,
        }
        self.decode = nn.Sequential(
            nn.Conv3d(latent_channels, hidden_channels * 2, 3, padding=1),
            nn.GroupNorm(8, hidden_channels * 2), nn.SiLU(),
            nn.ConvTranspose3d(hidden_channels * 2, hidden_channels, 4, stride=2, padding=1),
            nn.GroupNorm(8, hidden_channels), nn.SiLU(),
            nn.ConvTranspose3d(hidden_channels, hidden_channels, (3, 4, 4),
                               stride=(1, 2, 2), padding=(1, 1, 1)),
            nn.GroupNorm(8, hidden_channels), nn.SiLU(),
            nn.Conv3d(hidden_channels, out_channels, 3, padding=1),
            nn.Tanh(),
        )

    def forward(self, latents: torch.Tensor) -> torch.Tensor:
        if latents.ndim != 5 or latents.shape[1] != self.config["latent_channels"]:
            raise ValueError("latents must have shape [B,4,T,H,W]")
        return self.decode(latents)


class ZypherConditioningEncoderV001(nn.Module):
    """Small from-scratch token encoder; accepts Zypher byte-token IDs."""

    def __init__(self, vocab_size: int = 258, width: int = 256,
                 max_length: int = 256, layers: int = 2, heads: int = 4):
        super().__init__()
        if width % heads:
            raise ValueError("width must be divisible by heads")
        self.config = {
            "architecture": "learned byte-token embedding plus TransformerEncoder",
            "vocab_size": vocab_size, "width": width, "max_length": max_length,
            "layers": layers, "heads": heads, "padding_token_id": 0,
        }
        self.token_embedding = nn.Embedding(vocab_size, width, padding_idx=0)
        self.position_embedding = nn.Embedding(max_length, width)
        layer = nn.TransformerEncoderLayer(
            d_model=width, nhead=heads, dim_feedforward=width * 4,
            batch_first=True, norm_first=True, activation="gelu",
        )
        self.transformer = nn.TransformerEncoder(layer, num_layers=layers)
        self.norm = nn.LayerNorm(width)

    @staticmethod
    def tokenize(texts: list[str], max_length: int = 256) -> torch.Tensor:
        if not texts:
            raise ValueError("at least one text prompt is required")
        rows = []
        for text in texts:
            raw = text.encode("utf-8")[:max_length - 1]
            rows.append([1] + [byte + 2 for byte in raw])
        length = max(map(len, rows))
        tokens = torch.zeros((len(rows), length), dtype=torch.long)
        for index, row in enumerate(rows):
            tokens[index, :len(row)] = torch.tensor(row, dtype=torch.long)
        return tokens

    def forward(self, token_ids: torch.Tensor) -> torch.Tensor:
        # The Android ExecuTorch bridge currently feeds float32 token IDs;
        # cast inside the exported graph before the embedding lookup.
        if token_ids.is_floating_point():
            token_ids = token_ids.to(dtype=torch.long)
        if token_ids.ndim != 2 or token_ids.shape[1] < 1:
            raise ValueError("token_ids must have shape [B,L]")
        if token_ids.shape[1] > self.config["max_length"]:
            raise ValueError("token sequence exceeds configured max_length")
        if torch.any(token_ids < 0) or torch.any(token_ids >= self.config["vocab_size"]):
            raise ValueError("token ID outside configured vocabulary")
        positions = torch.arange(token_ids.shape[1], device=token_ids.device)
        hidden = self.token_embedding(token_ids) + self.position_embedding(positions)[None]
        padding_mask = token_ids.eq(0)
        hidden = self.transformer(hidden, src_key_padding_mask=padding_mask)
        hidden = self.norm(hidden)
        valid = (~padding_mask).unsqueeze(-1)
        pooled = (hidden * valid).sum(dim=1) / valid.sum(dim=1).clamp_min(1)
        return pooled
