cmake_minimum_required(VERSION 3.22.1)
project(zypher_vulkan_probe LANGUAGES CXX)

add_library(zypher_vulkan_probe SHARED vulkan_probe.cpp)

find_library(VULKAN_LIB vulkan REQUIRED)
find_library(LOG_LIB log REQUIRED)

target_link_libraries(zypher_vulkan_probe PRIVATE
    ${VULKAN_LIB}
    ${LOG_LIB}
)
target_compile_features(zypher_vulkan_probe PRIVATE cxx_std_17)
