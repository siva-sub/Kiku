cmake_minimum_required(VERSION 3.22.1)
project("kiku_llm" C CXX)

# llama.cpp for the notes and embedding slots (ADR-0011). Yomu's proven arm64 configuration: one CPU
# backend shared library per ARM feature level, loaded at runtime, plus KleidiAI so dotprod/i8mm/SME2
# kernels are reachable. No GPU, no OpenMP, no server/tools/HTTP: a phone text runtime only.
# Bound concurrent compiler RSS on development machines; this changes build scheduling, not inference.
set(KIKU_NATIVE_JOBS 2 CACHE STRING "Maximum simultaneous native compilations")
set_property(GLOBAL PROPERTY JOB_POOLS kiku_compile=${KIKU_NATIVE_JOBS} kiku_link=1)
set(CMAKE_JOB_POOL_COMPILE kiku_compile)
set(CMAKE_JOB_POOL_LINK kiku_link)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(LLAMA_BUILD_COMMON        ON  CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL             OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS          OFF CACHE BOOL "" FORCE)
set(LLAMA_LLGUIDANCE          OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS         OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS         OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER        OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP           OFF CACHE BOOL "" FORCE)
set(LLAMA_BLAS                OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP               OFF CACHE BOOL "" FORCE)
set(GGML_CUDA                 OFF CACHE BOOL "" FORCE)
set(GGML_METAL                OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN               OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE               OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS         ON  CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL           ON  CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
    set(GGML_CPU_KLEIDIAI     ON CACHE BOOL "" FORCE)
endif()

# Android 16 requires 16 KB page alignment for native libraries. NDK r27 still defaults shared objects
# to 4 KB; set it for llama.cpp's libraries as well as the JNI library so the whole dependency set is
# loadable on a 16 KB-page device, not just the one library Kiku names.
if(ANDROID)
    add_link_options("-Wl,-z,max-page-size=16384")
endif()

add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp llama.cpp)

find_library(log-lib log)

add_library(kiku_llm SHARED
    kiku_jni.cpp
    llama_runtime.cpp
    grammar_sampler.cpp
    chat_prompt.cpp)
target_include_directories(kiku_llm PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp/include
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp/common
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp/ggml/include)
target_compile_features(kiku_llm PRIVATE cxx_std_17)
# The chat-template engine throws; NDK CMake keeps exceptions on by default, but state it so a
# future -fno-exceptions flag from a parent project cannot silently turn a template failure into a crash.
target_compile_options(kiku_llm PRIVATE -fexceptions)
target_link_libraries(kiku_llm PUBLIC llama llama-common ${log-lib})
