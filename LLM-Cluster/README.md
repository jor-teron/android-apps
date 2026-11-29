# LLM Cluster

v0.1 — a private on-device LLM cluster for Android phones on the same Wi-Fi LAN. Requests are split across phones (not the model). One device can be a coordinator, a worker, or both.

## Features

- Worker HTTP API on port 8765 (`/status`, `/generate`, `/model`; PIN in the `X-PIN` header)
- Coordinator OpenAI-style API on port 8080 (`/v1/chat/completions`, `/v1/models`, `/v1/cluster`; PIN as a Bearer token)
- Workers are found automatically (NSD), with manual IPs as a fallback
- Default PIN is `0000` (for demo use)
- A worker pauses below 20% battery and resumes automatically when charging or back at 20% or more
- Each worker shows battery and temperature (no temperature limit in v0.1)
- Chats keep their history; thinking mode is on by default, with streaming, token count and tok/s
- The coordinator shows total tokens and average speed across workers
- Models page: in-app preset list, downloaded from Hugging Face. v0.1 ships with Qwen3 0.6B GGUF Q4_K_M only

Package: `com.jor.llmcluster`. UI is minimal: black OLED background with a green accent.

The model file is **not** in this repo. The preset downloads:

https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf

## llama.cpp

The native engine is [llama.cpp](https://github.com/ggml-org/llama.cpp) at tag **b12214**, included as a git submodule at `third_party/llama.cpp`. CMake already points at that path (`app/src/main/cpp/CMakeLists.txt`).

After cloning this repository:

```sh
git submodule update --init LLM-Cluster/third_party/llama.cpp
```

Or clone the whole repo with `--recurse-submodules`.

## Build

Requirements: JDK 17, Android SDK (platform 34, build-tools 34), NDK 28.2.13676358, CMake 3.31.6. Plain Java, no AndroidX libraries. AGP 8.5.2, Gradle 8.7 (wrapper included), minSdk 26, targetSdk 34, arm64-v8a only.

```sh
cd LLM-Cluster
echo "sdk.dir=/path/to/android-sdk" > local.properties
JAVA_HOME=/path/to/jdk-17 ./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

`tools/hosttest` and `tools/javatest` are optional host-side test sources. Their scripts still use absolute paths from the original build machine and are not a required part of the APK build.
