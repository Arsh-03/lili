cmake_minimum_required(VERSION 3.22.1)
project(jarvis_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Hard enforce air-gap telemetry disable flag.
add_compile_definitions(CACTUS_TELEMETRY=0)

# Strictly guard target ABI.
if(NOT "${ANDROID_ABI}" STREQUAL "arm64-v8a")
    message(FATAL_ERROR "JarvisCore only supports arm64-v8a (got ${ANDROID_ABI})")
endif()

add_library(jarvis_jni SHARED
    jarvis_jni.cpp
)

find_library(log-lib log)

# Auto-detect real Cactus v4 SDK placed under cpp/third_party/cactus/
set(CACTUS_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/cactus/include")
set(CACTUS_STATIC_LIB  "${CMAKE_CURRENT_SOURCE_DIR}/third_party/cactus/lib/${ANDROID_ABI}/libcactus.a")

if(EXISTS "${CACTUS_INCLUDE_DIR}/cactus.h" AND EXISTS "${CACTUS_STATIC_LIB}")
    message(STATUS "JarvisCore: Linking REAL Cactus v4 engine from ${CACTUS_STATIC_LIB}")
    add_library(cactus STATIC IMPORTED)
    set_target_properties(cactus PROPERTIES IMPORTED_LOCATION "${CACTUS_STATIC_LIB}")
    target_include_directories(jarvis_jni PRIVATE "${CACTUS_INCLUDE_DIR}")
    target_compile_definitions(jarvis_jni PRIVATE JARVIS_HAS_CACTUS=1)
    target_link_libraries(jarvis_jni cactus ${log-lib})
else()
    message(WARNING "JarvisCore: Cactus SDK not found at ${CACTUS_STATIC_LIB}. Building with explicit ENGINE_NOT_LINKED reporting (no mock AI output).")
    target_compile_definitions(jarvis_jni PRIVATE JARVIS_HAS_CACTUS=0)
    target_link_libraries(jarvis_jni ${log-lib})
endif()

# Optional sherpa-onnx native library check (also supported via AAR in app/libs/).
set(SHERPA_SO "${CMAKE_CURRENT_SOURCE_DIR}/third_party/sherpa-onnx/${ANDROID_ABI}/libsherpa-onnx-jni.so")
if(EXISTS "${SHERPA_SO}")
    message(STATUS "JarvisCore: Detected sherpa-onnx native lib at ${SHERPA_SO}")
    target_compile_definitions(jarvis_jni PRIVATE JARVIS_HAS_SHERPA_SO=1)
else()
    target_compile_definitions(jarvis_jni PRIVATE JARVIS_HAS_SHERPA_SO=0)
endif()
