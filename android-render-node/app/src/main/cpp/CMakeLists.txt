cmake_minimum_required(VERSION 3.22.1)
project(zypher_vulkan_probe LANGUAGES CXX)

find_program(GLSLC glslc REQUIRED)
find_package(Python3 REQUIRED COMPONENTS Interpreter)

set(SHADER_SOURCE ${CMAKE_CURRENT_SOURCE_DIR}/vulkan_compute.comp)
set(SHADER_BINARY ${CMAKE_CURRENT_BINARY_DIR}/vulkan_compute.spv)
set(SHADER_HEADER ${CMAKE_CURRENT_BINARY_DIR}/vulkan_compute_spv.h)

add_custom_command(
    OUTPUT ${SHADER_HEADER}
    COMMAND ${GLSLC} -fshader-stage=compute ${SHADER_SOURCE} -o ${SHADER_BINARY}
    COMMAND ${Python3_EXECUTABLE} ${CMAKE_CURRENT_SOURCE_DIR}/../../../../tools/embed_spirv.py ${SHADER_BINARY} ${SHADER_HEADER}
    DEPENDS ${SHADER_SOURCE}
    VERBATIM
)

add_library(zypher_vulkan_probe SHARED
    vulkan_probe.cpp
    vulkan_compute_probe.cpp
    ${SHADER_HEADER}
)
target_include_directories(zypher_vulkan_probe PRIVATE ${CMAKE_CURRENT_BINARY_DIR})

find_library(VULKAN_LIB vulkan REQUIRED)
find_library(LOG_LIB log REQUIRED)

target_link_libraries(zypher_vulkan_probe PRIVATE
    ${VULKAN_LIB}
    ${LOG_LIB}
)
target_compile_features(zypher_vulkan_probe PRIVATE cxx_std_17)
