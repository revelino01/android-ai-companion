cmake_minimum_required(VERSION 3.22.1)
project(claw_llm LANGUAGES C CXX)

# On-device model runtime for the agent: llama.cpp, built from source at a pinned tag.
# Static, CPU only, one library (libclaw_llm.so) in the APK. The model file is not bundled.

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(CLAW_LLAMA_TAG "b13418" CACHE STRING "llama.cpp tag to build")

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # Dot product and fp16 arithmetic: every 64-bit phone chip from about 2018 on.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
elseif(ANDROID_ABI STREQUAL "x86_64")
    # x86_64 Android is mostly emulators and Chromebooks. Without these, a cross build gets
    # no SIMD at all and runs several times slower. Needs a Haswell-class CPU or newer.
    foreach(opt GGML_SSE42 GGML_AVX GGML_AVX2 GGML_FMA GGML_F16C GGML_BMI2)
        set(${opt} ON CACHE BOOL "" FORCE)
    endforeach()
endif()

if(DEFINED CLAW_LLAMA_DIR)
    # Local checkout (offline builds): -DCLAW_LLAMA_DIR=/path/to/llama.cpp
    add_subdirectory(${CLAW_LLAMA_DIR} llama EXCLUDE_FROM_ALL)
else()
    include(FetchContent)
    FetchContent_Declare(
        llama
        GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
        GIT_TAG ${CLAW_LLAMA_TAG}
        GIT_SHALLOW TRUE
        GIT_PROGRESS FALSE
    )
    FetchContent_GetProperties(llama)
    if(NOT llama_POPULATED)
        FetchContent_Populate(llama)
        add_subdirectory(${llama_SOURCE_DIR} ${llama_BINARY_DIR} EXCLUDE_FROM_ALL)
    endif()
endif()

add_library(claw_llm SHARED claw_llm.cpp)
target_link_libraries(claw_llm PRIVATE llama ggml)
if(ANDROID)
    target_link_libraries(claw_llm PRIVATE android log)
    # 16 KB pages (Android 15+ devices)
    target_link_options(claw_llm PRIVATE "-Wl,-z,max-page-size=16384")
endif()
