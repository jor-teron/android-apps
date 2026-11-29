cmake_minimum_required(VERSION 3.22.1)
project("llmcluster" LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

# llama.cpp (pinned tag b12214) lives in third_party/llama.cpp
set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp)

# Shared libs with runtime-selected CPU variants (android armv8.0 baseline ... armv9),
# so cheap phones get the safe build and newer ones get dotprod/i8mm kernels.
set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)

add_subdirectory(${LLAMA_SRC} build-llama)

add_library(llmcluster SHARED engine.cpp jni_bridge.cpp)
target_include_directories(llmcluster PRIVATE ${LLAMA_SRC}/include ${LLAMA_SRC}/ggml/include)
target_compile_options(llmcluster PRIVATE -O3)
target_link_libraries(llmcluster llama ggml android log)

# AGP only packages SHARED targets it knows about; ggml's CPU variants are MODULE libraries
# loaded at runtime with dlopen, so copy them to a folder that build.gradle adds to jniLibs.
set(VARIANT_OUT ${CMAKE_CURRENT_LIST_DIR}/../../../build/ggml-variants/${ANDROID_ABI})
foreach(v android_armv8.0_1 android_armv8.2_1 android_armv8.2_2 android_armv8.6_1 android_armv9.0_1 android_armv9.2_1 android_armv9.2_2)
    if (TARGET ggml-cpu-${v})
        add_dependencies(llmcluster ggml-cpu-${v})
        add_custom_command(TARGET llmcluster POST_BUILD
            COMMAND ${CMAKE_COMMAND} -E make_directory ${VARIANT_OUT}
            COMMAND ${CMAKE_COMMAND} -E copy_if_different $<TARGET_FILE:ggml-cpu-${v}> ${VARIANT_OUT}/)
    endif()
endforeach()
