cmake_minimum_required(VERSION 3.22.1)

project(jarvis_llm LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)

# Android cross-compilation must not use host-native CPU detection.
if(ANDROID AND CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -march=armv8.2-a+dotprod+i8mm+fp16")
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -march=armv8.2-a+dotprod+i8mm+fp16")
    message(STATUS "JARVIS ARM64: NEON dotprod i8mm fp16; OpenMP disabled")
endif()

if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/CMakeLists.txt")
    message(FATAL_ERROR "llama.cpp sources are missing")
endif()

add_subdirectory(llama.cpp)

add_library(jarvis_llm SHARED
    jarvis_jni.cpp
)

set(JARVIS_PROMPT_BATCH 32 CACHE STRING "Prompt chunk size; set to 1 for diagnostic fallback")
target_compile_definitions(jarvis_llm PRIVATE JARVIS_PROMPT_BATCH=${JARVIS_PROMPT_BATCH})

target_link_libraries(jarvis_llm
    PRIVATE
    llama
    android
    log
)
