// Host sanity test for engine.cpp (not part of the APK)
#include "engine.h"
#include <cstdio>
#include <cstdlib>
int main(int argc, char ** argv) {
    if (argc < 2) { fprintf(stderr, "usage: host_test model.gguf\n"); return 1; }
    engine_backend_init(nullptr);
    std::string err;
    Engine * e = engine_load(argv[1], 4096, 4, err);
    if (!e) { fprintf(stderr, "load error: %s\n", err.c_str()); return 1; }
    printf("info: %s\n", engine_info(e).c_str());
    auto cb = [](const std::string & p) { fputs(p.c_str(), stdout); fflush(stdout); return true; };
    std::vector<EngineMsg> msgs = {{"user", "What is 17 * 3? Answer briefly."}};
    for (int round = 0; round < 3; round++) {
        bool thinking = round != 1;
        printf("\n===== round %d thinking=%d =====\n", round, thinking);
        EngineStats st = engine_generate(e, msgs, thinking, 400, cb);
        printf("\n----- ok=%d err=%s prompt=%d cached=%d gen=%d pp=%.0fms gen=%.0fms tok/s=%.1f finish=%s\n",
               st.ok, st.error.c_str(), st.prompt_tokens, st.cached_tokens, st.gen_tokens, st.prompt_ms, st.gen_ms,
               st.gen_tokens * 1000.0 / (st.gen_ms > 0 ? st.gen_ms : 1), st.finish_reason.c_str());
        msgs.push_back({"assistant", round == 0 ? "17 * 3 = 51." : "OK."});
        msgs.push_back({"user", round == 0 ? "Now say hello in Hindi, one line." : "Name 3 planets. One line."});
    }
    engine_free(e);
    return 0;
}
