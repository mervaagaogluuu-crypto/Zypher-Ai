import json
from pathlib import Path
import torch
from torch import nn
from executorch.exir import to_edge

class ZypherCoreMLPV006(nn.Module):
    """Zypher-defined untrained approximately one-million-parameter MLP."""
    def __init__(self):
        super().__init__()
        self.layers = nn.Sequential(
            nn.Linear(8, 1024), nn.ReLU(),
            nn.Linear(1024, 960), nn.ReLU(),
            nn.Linear(960, 16),
        )
        with torch.no_grad():
            generator = torch.Generator().manual_seed(6014)
            for parameter in self.parameters():
                parameter.copy_(torch.randn(parameter.shape, generator=generator) * 0.01)

    def forward(self, values):
        return self.layers(values)

def main():
    output_dir = Path("android-render-node/app/src/main/assets")
    output_dir.mkdir(parents=True, exist_ok=True)
    model = ZypherCoreMLPV006().eval()
    test_inputs = [
        [0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8],
        [0.8, 0.7, 0.6, 0.5, 0.4, 0.3, 0.2, 0.1],
        [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0],
        [1.0, -1.0, 0.5, -0.5, 0.25, -0.25, 0.75, -0.75],
        [-0.3, 0.9, -0.1, 0.7, -0.2, 0.5, -0.4, 0.8],
    ]
    example = torch.tensor([test_inputs[0]], dtype=torch.float32)
    program = to_edge(torch.export.export(model, (example,))).to_executorch()
    model_path = output_dir / "zypher_core_mlp_v006.pte"
    with model_path.open("wb") as file:
        program.write_to_file(file)
    vectors = []
    with torch.inference_mode():
        for values in test_inputs:
            expected = model(torch.tensor([values], dtype=torch.float32)).flatten().tolist()
            vectors.append({"input": values, "expectedOutput": expected})
    count = sum(parameter.numel() for parameter in model.parameters())
    assert count == 1008592, count
    metadata = {
        "model": "zypher-core-mlp-v006-1m",
        "coreVersion": "0.06",
        "architecture": "Linear(8,1024) -> ReLU -> Linear(1024,960) -> ReLU -> Linear(960,16)",
        "parameterCount": count,
        "testVectors": vectors,
        "trained": False,
        "seed": 6014,
        "purpose": "Zypher-defined approximately one-million-parameter untrained MLP for on-device CPU/Vulkan inference, numerical correctness, memory and latency validation. Not a trained generative model."
    }
    metadata_path = output_dir / "zypher_core_mlp_v006.json"
    metadata_path.write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    print(f"Exported CPU PTE bytes={model_path.stat().st_size}; parameters={count}; vectors={len(vectors)}")

if __name__ == "__main__":
    main()
