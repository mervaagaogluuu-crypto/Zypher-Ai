import json
from pathlib import Path

import torch
from torch import nn
from executorch.exir import to_edge


class ZypherCoreMLPV006(nn.Module):
    """Deterministic, untrained scaled MLP for on-device capacity measurements."""

    def __init__(self):
        super().__init__()
        self.layers = nn.Sequential(
            nn.Linear(8, 512),
            nn.ReLU(),
            nn.Linear(512, 512),
            nn.ReLU(),
            nn.Linear(512, 256),
            nn.ReLU(),
            nn.Linear(256, 64),
            nn.ReLU(),
            nn.Linear(64, 16),
        )
        with torch.no_grad():
            generator = torch.Generator().manual_seed(6005)
            for parameter in self.parameters():
                parameter.copy_(torch.randn(parameter.shape, generator=generator) * 0.02)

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
    exported = torch.export.export(model, (example,))
    program = to_edge(exported).to_executorch()

    model_path = output_dir / "zypher_core_mlp_v006.pte"
    with model_path.open("wb") as file:
        program.write_to_file(file)

    test_vectors = []
    with torch.inference_mode():
        for values in test_inputs:
            tensor = torch.tensor([values], dtype=torch.float32)
            expected = model(tensor).flatten().tolist()
            test_vectors.append({"input": values, "expectedOutput": expected})

    parameter_count = sum(parameter.numel() for parameter in model.parameters())
    architecture = (
        "Linear(8,512) -> ReLU -> Linear(512,512) -> ReLU -> "
        "Linear(512,256) -> ReLU -> Linear(256,64) -> ReLU -> Linear(64,16)"
    )
    metadata = {
        "model": "zypher-core-mlp-v006",
        "coreVersion": "0.06",
        "architecture": architecture,
        "parameterCount": parameter_count,
        "testVectors": test_vectors,
        "trained": False,
        "seed": 6005,
        "purpose": (
            "Scaled on-device ExecuTorch CPU inference, numerical correctness, "
            "process-memory and latency-distribution validation; not a generative model."
        ),
    }
    metadata_path = output_dir / "zypher_core_mlp_v006.json"
    metadata_path.write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")

    print(f"Exported {model_path} ({model_path.stat().st_size} bytes)")
    print(f"Parameters: {parameter_count}")
    print(f"Exported {len(test_vectors)} Core 0.06 validation vectors")
    print(f"Metadata: {metadata_path}")


if __name__ == "__main__":
    main()
