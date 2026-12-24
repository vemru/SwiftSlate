cmake_minimum_required(VERSION 3.22.1)
project(swiftslate_ondevice)

# Step 2 skeleton: proves the NDK/CMake pipeline end-to-end (arm64-v8a,
# 16 KB page alignment). The llama.cpp bridge replaces this stub in Step 3.
add_library(swiftslate_ondevice SHARED ondevice_jni.cpp)
target_link_options(swiftslate_ondevice PRIVATE "-Wl,-z,max-page-size=16384")
