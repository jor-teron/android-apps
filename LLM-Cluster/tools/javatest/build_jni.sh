#!/bin/bash
set -e
export PATH=/workspace/android-sdk/cmake/3.31.6/bin:$PATH
L=/workspace/llm-cluster/third_party/llama.cpp
B=/workspace/llm-cluster/tools/javatest/build-pic
J=/home/box/jdks/jdk-17.0.20.1+1
CPP=/workspace/llm-cluster/app/src/main/cpp
CC=/workspace/agent-tools/bin/zcc CXX=/workspace/agent-tools/bin/zc++ cmake -G Ninja -S $L -B $B -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DBUILD_SHARED_LIBS=OFF -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=ON > /dev/null
cmake --build $B -j8 --target llama > /dev/null
/workspace/agent-tools/bin/zc++ -O2 -std=c++17 -shared -fPIC -I/workspace/llm-cluster/tools/javatest/stubs/android_ndk -I$J/include -I$J/include/linux -I$CPP -I$L/include -I$L/ggml/include \
  $CPP/engine.cpp $CPP/jni_bridge.cpp -o $B/libllmcluster.so \
  -Wl,--whole-archive $B/src/libllama.a $B/ggml/src/libggml.a $B/ggml/src/libggml-cpu.a $B/ggml/src/libggml-base.a -Wl,--no-whole-archive -lpthread -ldl
echo JNI_OK
