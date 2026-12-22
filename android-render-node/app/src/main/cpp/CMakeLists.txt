cmake_minimum_required(VERSION 3.22.1)
project(zypher_vulkan_probe LANGUAGES CXX)

add_library(zypher_vulkan_probe SHARED vulkan_probe.cpp)
find_library(vulkan-lib vulkan)
find_library(log-lib log)
target_link_libraries(zypher_vulkan_probe PRIVATE ${vulkan-lib} ${log-lib})
target_compile_features(zypher_vulkan_probe PRIVATE cxx_std_17)
