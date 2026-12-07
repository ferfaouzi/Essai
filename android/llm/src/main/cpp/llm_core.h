// Minimal on-device text generation on top of llama.cpp (no network, no external service).
#pragma once
#include <atomic>
#include <functional>
#include <string>

struct llama_model;
struct llama_context;

namespace aimm {

struct GenParams {
    std::string prompt;        // fully formatted prompt (chat template already applied)
    std::string grammar;       // optional GBNF grammar, root rule "root"
    int max_tokens = 700;
    float temperature = 0.8f;
    float top_p = 0.92f;
    int top_k = 40;
    float repeat_penalty = 1.12f;
    unsigned int seed = 0;
};

class LlmEngine {
public:
    ~LlmEngine();
    // Loads a GGUF model from a path, or from an open FILE* positioned at the GGUF start (embedded files).
    bool load(const std::string &path, long offset, int n_ctx, int n_threads, std::string &error);
    bool loaded() const { return model_ != nullptr; }
    // Returns the generated text. on_piece receives valid UTF-8 chunks as they are produced; return false to stop.
    std::string generate(const GenParams &p, const std::function<bool(const std::string &)> &on_piece,
                         std::string &error, int &n_generated);
    void cancel() { cancel_ = true; }
    void unload();

private:
    llama_model *model_ = nullptr;
    llama_context *ctx_ = nullptr;
    int n_ctx_ = 0;
    std::atomic<bool> cancel_{false};
};

// Number of leading bytes of s that form complete UTF-8 sequences.
size_t utf8_complete_prefix(const std::string &s);

} // namespace aimm
