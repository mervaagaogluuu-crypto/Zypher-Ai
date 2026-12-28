"""Export a tiny diagnostic-only joint forward/backward model for Android.

This is a runtime capability probe, not a Zypher video model and not video training.
The exported PTE is created during CI packaging; all optimizer steps happen on-device.
"""
from __future__ import annotations
import argparse
from pathlib import Path
import torch
import torch.nn.functional as F
from torch import nn
from torch.export import export
from torch.export.experimental import _export_forward_backward
from executorch.exir import ExecutorchBackendConfig, to_edge

class TrainingProbe(nn.Module):
    def __init__(self) -> None:
        super().__init__()
        self.projection = nn.Linear(1, 1, bias=True)
    def forward(self, inputs: torch.Tensor, targets: torch.Tensor):
        prediction = self.projection(inputs)
        loss = F.mse_loss(prediction, targets)
        return loss, prediction.detach()

def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    torch.manual_seed(451)
    model = TrainingProbe()
    inputs = torch.tensor([[0.0], [1.0], [2.0], [3.0]], dtype=torch.float32)
    targets = torch.tensor([[1.0], [3.0], [5.0], [7.0]], dtype=torch.float32)
    exported = export(model, (inputs, targets), strict=True)
    joint = _export_forward_backward(exported)
    edge = to_edge(joint)
    program = edge.to_executorch(config=ExecutorchBackendConfig(external_mutable_weights=False))
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("wb") as stream:
        program.write_to_file(stream)
    if not output.is_file() or output.stat().st_size <= 0:
        raise SystemExit("Training probe PTE was not exported.")
    print(f"Exported diagnostic-only on-device training probe: {output} ({output.stat().st_size} bytes)")

if __name__ == "__main__":
    main()
