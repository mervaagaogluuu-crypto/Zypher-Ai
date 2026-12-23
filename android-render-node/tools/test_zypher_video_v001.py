"""Fast CPU-only architecture and optimizer smoke test."""
import tempfile
from pathlib import Path

import torch

from zypher_video_model_v001 import ZypherVideoDiffusionV001


def main():
    torch.manual_seed(9041)
    model = ZypherVideoDiffusionV001()
    video = torch.randn(2, 4, 3, 8, 8)
    timestep = torch.tensor([12, 740])
    condition = torch.randn(2, 256)
    output = model(video, timestep, condition)
    assert output.shape == video.shape
    loss = output.square().mean()
    loss.backward()
    assert all(parameter.grad is not None for parameter in model.parameters())
    optimizer = torch.optim.AdamW(model.parameters(), lr=1e-4)
    optimizer.step()
    count = sum(parameter.numel() for parameter in model.parameters())
    assert count > 100_000
    print(f"PASS shape={tuple(output.shape)} parameters={count} backward=ok optimizer=ok")


if __name__ == "__main__":
    main()
