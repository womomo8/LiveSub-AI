cmake_minimum_required(VERSION 3.22.1)

project(livesub_voxnexus_translation LANGUAGES C CXX)

include(FetchContent)

# --------------------------------------------------
# 1. 基础编译设置
# --------------------------------------------------

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# VoxNexus 及其依赖需要参与 JNI 共享库链接。
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# LiveSub AI 当前只需要静态链接翻译引擎及其依赖，
# 最终只向 Android 提供一个 JNI 共享库。
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# --------------------------------------------------
# 2. 禁用不需要的 llama.cpp 功能
# --------------------------------------------------

set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD OFF CACHE BOOL "" FORCE)

# --------------------------------------------------
# 3. 禁用不适用于当前 Android ARM32 目标的后端
# --------------------------------------------------

set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)

set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)

set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_HIP OFF CACHE BOOL "" FORCE)
set(GGML_MUSA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_SYCL OFF CACHE BOOL "" FORCE)
set(GGML_RPC OFF CACHE BOOL "" FORCE)
set(GGML_HEXAGON OFF CACHE BOOL "" FORCE)

set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)

# --------------------------------------------------
# 4. 获取固定版本的 VoxNexus 官方源码
# --------------------------------------------------

FetchContent_Declare(
    voxnexus_mt_source
    GIT_REPOSITORY https://github.com/VoxNexusAI/voxnexus-mt.cpp.git
    GIT_TAG v0.1.3
    GIT_SHALLOW TRUE
)

FetchContent_MakeAvailable(voxnexus_mt_source)

# --------------------------------------------------
# 5. 只添加 VoxNexus 翻译库
# --------------------------------------------------

# 官方根 CMake 已经建立 llama 和 ggml 底层目标。
# 这里单独添加翻译库目录，不启用其他工具。
add_subdirectory(
    ${voxnexus_mt_source_SOURCE_DIR}/tools/voxnexus-mt
    ${CMAKE_CURRENT_BINARY_DIR}/voxnexus-mt
    EXCLUDE_FROM_ALL
)

# --------------------------------------------------
# 6. 构建 LiveSub AI 自己的 JNI 共享库
# --------------------------------------------------

add_library(
    livesub_voxnexus
    SHARED
    voxnexus_translation_jni.cpp
)

target_compile_features(
    livesub_voxnexus
    PRIVATE
    cxx_std_17
)

target_link_libraries(
    livesub_voxnexus
    PRIVATE
    voxnexus-mt
)
