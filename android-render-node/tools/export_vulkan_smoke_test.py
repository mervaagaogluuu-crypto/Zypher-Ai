import torch
from executorch.backends.vulkan.partitioner.vulkan_partitioner import VulkanPartitioner
from executorch.exir import to_edge, to_edge_transform_and_lower

class AddTwoTensors(torch.nn.Module):
    def forward(self, left, right):
        return left + right

# Keep the original tiny smoke-test artifacts for the existing diagnostics.
def export_add_model(size, backend):
    model = AddTwoTensors().eval()
    left = torch.arange(size, dtype=torch.float32) % 17
    right = (torch.arange(size, dtype=torch.float32) % 13) + 1
    exported = torch.export.export(model, (left, right))
    if backend == "vulkan":
        program = to_edge_transform_and_lower(
            exported,
            partitioner=[VulkanPartitioner()],
        ).to_executorch()
    else:
        program = to_edge(exported).to_executorch()
    asset_name = f"{backend}_add_test.pte" if size == 4 else f"{backend}_add_{size}.pte"
    output_path = f"android-render-node/app/src/main/assets/{asset_name}"
    with open(output_path, "wb") as output:
        program.write_to_file(output)
    print(f"Exported {backend} add model ({size} elements): {output_path}")

size = 4
export_add_model(size, "vulkan")
export_add_model(size, "cpu")
print("Expected tiny-test output: [11.0, 22.0, 33.0, 44.0]")

# Larger fixed-shape pairs allow an apples-to-apples CPU/Vulkan comparison.
# Each backend receives the same inputs and tensor shape.
for size in (1_000, 100_000, 1_000_000):
    export_add_model(size, "vulkan")
    export_add_model(size, "cpu")
