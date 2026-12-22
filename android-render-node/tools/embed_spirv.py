import pathlib
import sys

source = pathlib.Path(sys.argv[1]).read_bytes()
target = pathlib.Path(sys.argv[2])
target.parent.mkdir(parents=True, exist_ok=True)
values = ", ".join(f"0x{byte:02x}" for byte in source)
target.write_text(
    "#pragma once\n#include <cstddef>\n#include <cstdint>\n"
    f"static const uint32_t kVulkanComputeShader[] = {{{values}}};\n"
    "static const size_t kVulkanComputeShaderSize = sizeof(kVulkanComputeShader);\n",
    encoding="utf-8",
)
print(f"Embedded {len(source)} SPIR-V bytes into {target}")
