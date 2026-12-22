import torch
from executorch.backends.vulkan.partitioner.vulkan_partitioner import VulkanPartitioner
from executorch.exir import to_edge, to_edge_transform_and_lower

class AddTwoTensors(torch.nn.Module):
    def forward(self, left, right):
        return left + right

model = AddTwoTensors().eval()
left = torch.tensor([1.0, 2.0, 3.0, 4.0], dtype=torch.float32)
right = torch.tensor([10.0, 20.0, 30.0, 40.0], dtype=torch.float32)
expected = torch.tensor([11.0, 22.0, 33.0, 44.0], dtype=torch.float32)

exported = torch.export.export(model, (left, right))
lowered = to_edge_transform_and_lower(
    exported,
    partitioner=[VulkanPartitioner()],
).to_executorch()

out_path = "android-render-node/app/src/main/assets/vulkan_add_test.pte"
with open(out_path, "wb") as output:
    lowered.write_to_file(output)

print(f"Exported Vulkan-partitioned smoke-test model: {out_path}")
print(f"Expected output: {expected.tolist()}")

# Export the same graph without Vulkan lowering as a portable CPU baseline.
# The Android app loads this separate artifact for its CPU comparison.
cpu_program = to_edge(exported).to_executorch()
cpu_out_path = "android-render-node/app/src/main/assets/cpu_add_test.pte"
with open(cpu_out_path, "wb") as output:
    cpu_program.write_to_file(output)

print(f"Exported portable CPU smoke-test model: {cpu_out_path}")
