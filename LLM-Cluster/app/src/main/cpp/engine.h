// LLM Cluster - minimal llama.cpp inference engine (no JNI deps, host-testable)
#pragma once
#include <functional>
#include <string>
#include <vector>

struct EngineMsg {
    std::string role;
    std::string content;
};

struct EngineStats {
    bool ok = false;
    std::string error;
    int prompt_tokens = 0;      // tokens in the formatted prompt
    int cached_tokens = 0;      // prompt tokens reused from KV cache
    int gen_tokens = 0;         // generated tokens
    double prompt_ms = 0;       // prompt processing time
    double gen_ms = 0;          // generation time
    int dropped_messages = 0;   // oldest messages dropped to fit context
    std::string finish_reason;  // stop | length | abort
};

// return false to abort generation
using PieceCallback = std::function<bool(const std::string & utf8_piece)>;

struct Engine;

void         engine_backend_init(const char * backend_dir /* may be null */);
Engine *     engine_load(const std::string & path, int n_ctx, int n_threads, std::string & err);
void         engine_free(Engine * e);
EngineStats  engine_generate(Engine * e, const std::vector<EngineMsg> & msgs, bool thinking,
                             int max_tokens, const PieceCallback & cb);
std::string  engine_info(Engine * e);
