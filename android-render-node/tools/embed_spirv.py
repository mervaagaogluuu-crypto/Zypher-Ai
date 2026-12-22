import pathlib
import struct
import sys

source = pathlib.Path(sys.argv[1]).read_bytes()
if len(source) % 4:
    raise SystemExit("SPIR-V bytecode length must be divisible by four")
words = struct.unpack("<" + "I" * (len(source) // 4), source)
target = pathlib.Path(sys.argv[2])
target.parent.mkdir(parents=True, exist_ok=True)
values = ", ".join(f"0x{word:08x}u" for word in words)
target.write_text(
    "#pragma once\n#include <cstddef>\n#include <cstdint>\n"
    f"static const uint32_t kVulkanComputeShader[] = {{{values}}};\n"
    "static const size_t kVulkanComputeShaderSize = sizeof(kVulkanComputeShader);\n",
    encoding="utf-8",
)
print(f"Embedded {len(source)} SPIR-V bytes ({len(words)} words) into {target}")
