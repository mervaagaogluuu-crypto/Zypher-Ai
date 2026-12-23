from pathlib import Path
import torch
from torch import nn
from executorch.backends.vulkan.partitioner.vulkan_partitioner import VulkanPartitioner
from executorch.exir import to_edge_transform_and_lower

class ZypherCoreMLPV006(nn.Module):
    """Same approximately one-million-parameter MLP, partitioned for Vulkan."""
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
    root = Path("android-render-node/app/src/main/assets")
    root.mkdir(parents=True, exist_ok=True)
    model = ZypherCoreMLPV006().eval()
    example = torch.tensor([[0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8]], dtype=torch.float32)
    lowered = to_edge_transform_and_lower(
        torch.export.export(model, (example,)),
        partitioner=[VulkanPartitioner()],
    ).to_executorch()
    path = root / "zypher_core_mlp_v006_vulkan.pte"
    with path.open("wb") as file:
        lowered.write_to_file(file)
    count = sum(parameter.numel() for parameter in model.parameters())
    assert count == 1008592, count
    assert path.stat().st_size > 0
    print(f"Exported Vulkan PTE bytes={path.stat().st_size}; parameters={count}")

if __name__ == "__main__":
    main()
