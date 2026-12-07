// Host-side driver for the same llm_core used in the app: CI runs it with the real bundled model and the exact
// prompts/grammars produced by the app's Kotlin code, and prints the generated lyrics in the build log.
#include <chrono>
#include <cstdio>
#include <fstream>
#include <sstream>
#include <thread>

#include "llama.h"
#include "ggml-backend.h"
#include "../../android/llm/src/main/cpp/llm_core.h"

static std::string read_file(const char *p) {
    std::ifstream f(p, std::ios::binary);
    std::stringstream ss; ss << f.rdbuf(); return ss.str();
}

int main(int argc, char **argv) {
    if (argc < 4) { fprintf(stderr, "usage: %s model.gguf prompt.txt grammar.txt [max_tokens] [seed]\n", argv[0]); return 2; }
    llama_backend_init();
    aimm::LlmEngine e;
    std::string err;
    int threads = (int) std::max(2u, std::thread::hardware_concurrency());
    if (!e.load(argv[1], 0, 4096, threads, err)) { fprintf(stderr, "load error: %s\n", err.c_str()); return 1; }
    aimm::GenParams p;
    p.prompt = read_file(argv[2]);
    p.grammar = read_file(argv[3]);
    if (argc > 4) p.max_tokens = atoi(argv[4]);
    if (argc > 5) p.seed = (unsigned) atoi(argv[5]);
    auto t0 = std::chrono::steady_clock::now();
    int n = 0;
    std::string out = e.generate(p, [](const std::string &s) { fputs(s.c_str(), stdout); fflush(stdout); return true; }, err, n);
    double sec = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    printf("\n---\n%d tokens in %.1f s (%.1f tok/s)%s%s\n", n, sec, n / sec, err.empty() ? "" : " error: ", err.c_str());
    return err.empty() ? 0 : 1;
}
