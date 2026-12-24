cmake_minimum_required(VERSION 3.22.1)
project(zypher_vulkan_probe LANGUAGES CXX)

set(ZYPHER_THEORA_ROOT "$ENV{THEORA_ANDROID_PREFIX}" CACHE PATH "Android ARM64 libtheora build prefix")
if(NOT EXISTS "${ZYPHER_THEORA_ROOT}/lib/libtheoradec.a" OR NOT EXISTS "${ZYPHER_THEORA_ROOT}/lib/libogg.a")
    message(FATAL_ERROR "Theora decoder libraries are missing. Run tools/build_theora_android.sh before Gradle.")
endif()
add_library(zypher_theoradec STATIC IMPORTED)
set_target_properties(zypher_theoradec PROPERTIES IMPORTED_LOCATION "${ZYPHER_THEORA_ROOT}/lib/libtheoradec.a")
add_library(zypher_ogg STATIC IMPORTED)
set_target_properties(zypher_ogg PROPERTIES IMPORTED_LOCATION "${ZYPHER_THEORA_ROOT}/lib/libogg.a")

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
    theora_decoder_jni.cpp
    ${SHADER_HEADER}
)
target_include_directories(zypher_vulkan_probe PRIVATE ${CMAKE_CURRENT_BINARY_DIR} ${ZYPHER_THEORA_ROOT}/include)

find_library(VULKAN_LIB vulkan REQUIRED)
find_library(LOG_LIB log REQUIRED)
find_library(MATH_LIB m REQUIRED)

target_link_libraries(zypher_vulkan_probe PRIVATE
    ${VULKAN_LIB}
    ${LOG_LIB}
    ${MATH_LIB}
    zypher_theoradec
    zypher_ogg
)
target_compile_features(zypher_vulkan_probe PRIVATE cxx_std_17)
