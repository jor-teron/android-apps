#!/bin/bash
set -e
export PATH=/workspace/android-sdk/cmake/3.31.6/bin:$PATH
L=/workspace/llm-cluster/third_party/llama.cpp
B=/workspace/llm-cluster/tools/hosttest/build
CC=/workspace/agent-tools/bin/zcc CXX=/workspace/agent-tools/bin/zc++ cmake -G Ninja -S $L -B $B -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=ON
cmake --build $B -j8 --target llama
/workspace/agent-tools/bin/zc++ -O2 -std=c++17 -I/workspace/llm-cluster/app/src/main/cpp -I$L/include -I$L/ggml/include /workspace/llm-cluster/app/src/main/cpp/engine.cpp host_test.cpp -o $B/host_test \
  $B/src/libllama.a $B/ggml/src/libggml.a $B/ggml/src/libggml-cpu.a $B/ggml/src/libggml-base.a -lpthread -ldl
echo HOST_BUILD_OK
