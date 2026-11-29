#include "engine.h"
#include "llama.h"
#include "ggml-backend.h"

#include <algorithm>
#include <chrono>
#include <cstring>
#include <mutex>

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int n_ctx = 0;
    int n_batch = 256;
    int n_threads = 4;
    std::string tmpl;                 // model's chat template (may be empty)
    std::vector<llama_token> cache;   // tokens currently in KV cache (seq 0)
    std::mutex mu;
};

static double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

void engine_backend_init(const char * backend_dir) {
    static bool inited = false;
    if (inited) return;
    inited = true;
    if (backend_dir && *backend_dir) {
        ggml_backend_load_all_from_path(backend_dir);
    } else {
        ggml_backend_load_all();
    }
    llama_backend_init();
}

Engine * engine_load(const std::string & path, int n_ctx, int n_threads, std::string & err) {
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) { err = "failed to load model: " + path; return nullptr; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = n_ctx;
    cp.n_batch = 256;
    cp.n_ubatch = 256;
    // q8_0 KV cache halves memory on cheap phones (needs flash attention); falls back to f16
    cp.type_k = GGML_TYPE_Q8_0;
    cp.type_v = GGML_TYPE_Q8_0;
    cp.n_seq_max = 1;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        cp.type_k = GGML_TYPE_F16;
        cp.type_v = GGML_TYPE_F16;
        ctx = llama_init_from_model(model, cp);
    }
    if (!ctx) { llama_model_free(model); err = "failed to create context"; return nullptr; }

    Engine * e = new Engine();
    e->model = model;
    e->ctx = ctx;
    e->vocab = llama_model_get_vocab(model);
    e->n_ctx = (int) llama_n_ctx(ctx);
    e->n_threads = n_threads;
    const char * t = llama_model_chat_template(model, nullptr);
    if (t) e->tmpl = t;
    return e;
}

void engine_free(Engine * e) {
    if (!e) return;
    std::lock_guard<std::mutex> lk(e->mu);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

std::string engine_info(Engine * e) {
    std::string s = "ctx=" + std::to_string(e ? e->n_ctx : 0) + " threads=" + std::to_string(e ? e->n_threads : 0);
    s += " backends=";
    for (size_t i = 0; i < ggml_backend_reg_count(); i++) {
        s += ggml_backend_reg_name(ggml_backend_reg_get(i));
        s += ",";
    }
    return s;
}

// ChatML (Qwen) formatting; prefers llama.cpp's template engine, falls back to manual ChatML.
static std::string format_chat(Engine * e, const std::vector<EngineMsg> & msgs, size_t start, bool thinking) {
    std::vector<llama_chat_message> cm;
    // keep a leading system message even when older turns are dropped
    if (start > 0 && !msgs.empty() && msgs[0].role == "system") cm.push_back({msgs[0].role.c_str(), msgs[0].content.c_str()});
    for (size_t i = start; i < msgs.size(); i++) cm.push_back({msgs[i].role.c_str(), msgs[i].content.c_str()});

    std::string out;
    const char * tmpl = e->tmpl.empty() ? "chatml" : e->tmpl.c_str();
    size_t total = 0;
    for (auto & m : cm) total += strlen(m.content) + 32;
    std::vector<char> buf(total * 2 + 256);
    int n = llama_chat_apply_template(tmpl, cm.data(), cm.size(), true, buf.data(), (int) buf.size());
    if (n > (int) buf.size()) {
        buf.resize(n + 1);
        n = llama_chat_apply_template(tmpl, cm.data(), cm.size(), true, buf.data(), (int) buf.size());
    }
    if (n > 0) {
        out.assign(buf.data(), n);
    } else {
        for (auto & m : cm) { out += "<|im_start|>"; out += m.role; out += "\n"; out += m.content; out += "<|im_end|>\n"; }
        out += "<|im_start|>assistant\n";
    }
    // Qwen3: enable_thinking=false == pre-filled empty think block
    if (!thinking) out += "<think>\n\n</think>\n\n";
    return out;
}

static std::vector<llama_token> tokenize(Engine * e, const std::string & text) {
    int n = -llama_tokenize(e->vocab, text.c_str(), (int) text.size(), nullptr, 0, true, true);
    std::vector<llama_token> toks(std::max(n, 0));
    if (n > 0) llama_tokenize(e->vocab, text.c_str(), (int) text.size(), toks.data(), n, true, true);
    return toks;
}

// length of the longest prefix of s that is complete UTF-8
static size_t utf8_valid_prefix(const std::string & s) {
    size_t i = 0, n = s.size();
    while (i < n) {
        unsigned char c = (unsigned char) s[i];
        size_t len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 1;
        if (i + len > n) break;
        i += len;
    }
    return i;
}

EngineStats engine_generate(Engine * e, const std::vector<EngineMsg> & msgs, bool thinking,
                            int max_tokens, const PieceCallback & cb) {
    EngineStats st;
    if (!e) { st.error = "model not loaded"; return st; }
    std::lock_guard<std::mutex> lk(e->mu);
    if (msgs.empty()) { st.error = "no messages"; return st; }
    if (max_tokens <= 0) max_tokens = 1024;

    // --- fit prompt into context, dropping the oldest turns first ---
    const int reserve = std::min(max_tokens, e->n_ctx / 2);
    size_t start = (msgs[0].role == "system") ? 1 : 0;
    std::vector<llama_token> prompt;
    while (true) {
        prompt = tokenize(e, format_chat(e, msgs, start, thinking));
        if ((int) prompt.size() + reserve <= e->n_ctx || start + 1 >= msgs.size()) break;
        start++;
        st.dropped_messages++;
    }
    if ((int) prompt.size() >= e->n_ctx - 16) { st.error = "prompt too long for context"; return st; }
    st.prompt_tokens = (int) prompt.size();
    const int gen_limit = std::min(max_tokens, e->n_ctx - (int) prompt.size() - 1);

    // --- KV cache prefix reuse ---
    llama_memory_t mem = llama_get_memory(e->ctx);
    size_t common = 0;
    while (common < e->cache.size() && common < prompt.size() && e->cache[common] == prompt[common]) common++;
    if (common == prompt.size()) common--;   // need at least one token to get logits
    if (!llama_memory_seq_rm(mem, 0, (llama_pos) common, -1)) {
        llama_memory_clear(mem, true);
        common = 0;
    }
    e->cache.resize(common);
    st.cached_tokens = (int) common;

    // --- prompt processing ---
    double t0 = now_ms();
    for (size_t i = common; i < prompt.size(); i += e->n_batch) {
        int n = (int) std::min((size_t) e->n_batch, prompt.size() - i);
        llama_batch b = llama_batch_get_one(prompt.data() + i, n);
        if (llama_decode(e->ctx, b) != 0) {
            llama_memory_clear(mem, true);
            e->cache.clear();
            st.error = "decode failed (prompt)";
            return st;
        }
        e->cache.insert(e->cache.end(), prompt.begin() + i, prompt.begin() + i + n);
    }
    double t1 = now_ms();
    st.prompt_ms = t1 - t0;

    // --- sampler (Qwen3 recommended settings) ---
    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(e->vocab), 64, 1.0f, 0.0f, thinking ? 0.5f : 0.8f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(thinking ? 0.95f : 0.8f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(thinking ? 0.6f : 0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string pending;
    st.finish_reason = "length";
    for (int i = 0; i < gen_limit; i++) {
        llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, tok)) { st.finish_reason = "stop"; break; }
        st.gen_tokens++;

        char buf[256];
        int n = llama_token_to_piece(e->vocab, tok, buf, sizeof(buf), 0, true);
        if (n > 0) pending.append(buf, n);
        size_t ok = utf8_valid_prefix(pending);
        if (ok > 0) {
            std::string piece = pending.substr(0, ok);
            pending.erase(0, ok);
            if (!cb(piece)) { st.finish_reason = "abort"; break; }
        }
        llama_batch b = llama_batch_get_one(&tok, 1);
        if (llama_decode(e->ctx, b) != 0) { st.finish_reason = "error"; break; }
        e->cache.push_back(tok);
    }
    if (!pending.empty() && st.finish_reason != "abort") cb(pending);
    llama_sampler_free(smpl);
    st.gen_ms = now_ms() - t1;
    st.ok = true;
    return st;
}
