import json
from pathlib import Path

import torch
from torch import nn
from executorch.backends.vulkan.partitioner.vulkan_partitioner import VulkanPartitioner
from executorch.exir import to_edge_transform_and_lower


class ZypherCoreMLPV006(nn.Module):
    """Same deterministic Core 0.06 MLP, exported for ExecuTorch Vulkan."""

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
    root = Path("android-render-node/app/src/main/assets")
    root.mkdir(parents=True, exist_ok=True)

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
    lowered = to_edge_transform_and_lower(
        exported,
        partitioner=[VulkanPartitioner()],
    ).to_executorch()

    model_path = root / "zypher_core_mlp_v006_vulkan.pte"
    with model_path.open("wb") as file:
        lowered.write_to_file(file)

    # executor_runner accepts raw tensor bytes through --inputs.
    input_path = root / "zypher_core_mlp_v006_input.bin"
    torch.tensor([test_inputs[0]], dtype=torch.float32).numpy().tofile(input_path)

    vectors = []
    with torch.inference_mode():
        for values in test_inputs:
            output = model(torch.tensor([values], dtype=torch.float32)).flatten().tolist()
            vectors.append({"input": values, "expectedOutput": output})

    parameter_count = sum(parameter.numel() for parameter in model.parameters())
    metadata = {
        "model": "zypher-core-mlp-v006-vulkan",
        "coreVersion": "0.06",
        "architecture": (
            "Linear(8,512) -> ReLU -> Linear(512,512) -> ReLU -> "
            "Linear(512,256) -> ReLU -> Linear(256,64) -> ReLU -> Linear(64,16)"
        ),
        "parameterCount": parameter_count,
        "dtype": "float32",
        "seed": 6005,
        "trained": False,
        "backend": "ExecuTorch VulkanPartitioner",
        "delegationRequested": True,
        "testVectors": vectors,
        "purpose": (
            "Vulkan delegate partitioning and on-device event-trace validation. "
            "Runtime trace must confirm actual Vulkan delegate/shader execution; "
            "unsupported operators may remain on the portable CPU path."
        ),
        "artifactBytes": model_path.stat().st_size,
        "inputFile": input_path.name,
        "inputFileBytes": input_path.stat().st_size,
        "inputTensorShape": [1, 8],
        "inputTensorDtype": "float32",
    }
    metadata_path = root / "zypher_core_mlp_v006_vulkan.json"
    metadata_path.write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")

    assert model_path.stat().st_size > 0
    assert input_path.stat().st_size == 8 * 4
    assert len(vectors) == 5
    print(f"Exported {model_path} ({model_path.stat().st_size} bytes)")
    print(f"Parameters: {parameter_count}")
    print(f"Vulkan partitioner: {VulkanPartitioner.__name__}")
    print(f"Validation vectors: {len(vectors)}")
    print(f"Input tensor: {input_path} ({input_path.stat().st_size} bytes)")
    print(f"Metadata: {metadata_path}")


if __name__ == "__main__":
    main()
