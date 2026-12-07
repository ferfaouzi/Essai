#include "llm_core.h"

#include <algorithm>
#include <cstdio>
#include <vector>

#include "llama.h"

namespace aimm {

size_t utf8_complete_prefix(const std::string &s) {
    size_t n = s.size();
    // walk back over at most 3 continuation bytes to find the start of the last sequence
    size_t i = n;
    int back = 0;
    while (i > 0 && back < 4) {
        unsigned char c = (unsigned char) s[i - 1];
        if ((c & 0xC0) == 0x80) { i--; back++; continue; }
        size_t need = (c & 0x80) == 0 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 1;
        size_t have = n - (i - 1);
        return have >= need ? n : i - 1;
    }
    return n;
}

LlmEngine::~LlmEngine() { unload(); }

void LlmEngine::unload() {
    if (ctx_) { llama_free(ctx_); ctx_ = nullptr; }
    if (model_) { llama_model_free(model_); model_ = nullptr; }
}

static bool abort_cb(void *data) {
    return ((std::atomic<bool> *) data)->load();
}

bool LlmEngine::load(const std::string &path, long offset, int n_ctx, int n_threads, std::string &error) {
    unload();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    if (offset > 0) {
        FILE *f = fopen(path.c_str(), "rb");
        if (!f) { error = "cannot_open_model"; return false; }
        if (fseek(f, offset, SEEK_SET) != 0) { fclose(f); error = "cannot_seek_model"; return false; }
        model_ = llama_model_load_from_file_ptr(f, mp);
        fclose(f);
    } else {
        model_ = llama_model_load_from_file(path.c_str(), mp);
    }
    if (!model_) { error = "model_load_failed"; return false; }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = n_ctx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = &cancel_;
    ctx_ = llama_init_from_model(model_, cp);
    if (!ctx_) { unload(); error = "context_init_failed"; return false; }
    n_ctx_ = (int) llama_n_ctx(ctx_);
    return true;
}

std::string LlmEngine::generate(const GenParams &p, const std::function<bool(const std::string &)> &on_piece,
                                std::string &error, int &n_generated) {
    n_generated = 0;
    cancel_ = false;
    if (!model_ || !ctx_) { error = "model_not_loaded"; return ""; }
    const llama_vocab *vocab = llama_model_get_vocab(model_);
    llama_memory_clear(llama_get_memory(ctx_), true);

    int n_prompt = -llama_tokenize(vocab, p.prompt.c_str(), (int) p.prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> tokens(std::max(n_prompt, 1));
    if (llama_tokenize(vocab, p.prompt.c_str(), (int) p.prompt.size(), tokens.data(), (int) tokens.size(), true, true) < 0) {
        error = "tokenize_failed"; return "";
    }
    if (n_prompt + p.max_tokens > n_ctx_) { error = "prompt_too_long"; return ""; }

    auto chain_params = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(chain_params);
    if (!p.grammar.empty()) {
        llama_sampler *g = llama_sampler_init_grammar(vocab, p.grammar.c_str(), "root");
        if (!g) { llama_sampler_free(smpl); error = "grammar_invalid"; return ""; }
        llama_sampler_chain_add(smpl, g);
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(p.top_k));
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 256, p.repeat_penalty, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(p.top_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(p.temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(p.seed));

    llama_batch_ext *batch = llama_batch_ext_init(ctx_);
    std::string out, pending;
    int pos = 0;
    // prompt, in chunks of n_batch
    const int chunk = 512;
    for (int start = 0; start < n_prompt; start += chunk) {
        int n = std::min(chunk, n_prompt - start);
        llama_batch_ext_clear(batch);
        for (int i = 0; i < n; i++) {
            int idx = llama_batch_ext_add_token(batch, 0, tokens[start + i]);
            llama_pos ps = pos + i;
            llama_batch_ext_set_pos(batch, idx, &ps);
        }
        if (start + n == n_prompt) llama_batch_ext_set_output_logits(batch, n - 1, true);
        int rc = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch);
        if (rc != 0) {
            error = cancel_ ? "cancelled" : "decode_failed";
            llama_batch_ext_free(batch); llama_sampler_free(smpl); return "";
        }
        pos += n;
    }
    bool stopped = false;
    while (n_generated < p.max_tokens && !stopped) {
        if (cancel_) { error = "cancelled"; break; }
        llama_token t = llama_sampler_sample(smpl, ctx_, -1);
        if (llama_vocab_is_eog(vocab, t)) break;
        char buf[256];
        int len = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
        if (len < 0) { error = "detokenize_failed"; break; }
        pending.append(buf, len);
        size_t ok = utf8_complete_prefix(pending);
        if (ok > 0) {
            std::string piece = pending.substr(0, ok);
            pending.erase(0, ok);
            out += piece;
            if (on_piece && !on_piece(piece)) stopped = true;
        }
        n_generated++;
        llama_batch_ext_clear(batch);
        int idx = llama_batch_ext_add_token(batch, 0, t);
        llama_pos ps = pos;
        llama_batch_ext_set_pos(batch, idx, &ps);
        llama_batch_ext_set_output_logits(batch, idx, true);
        if (llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            error = cancel_ ? "cancelled" : "decode_failed"; break;
        }
        pos++;
    }
    out += pending;
    llama_batch_ext_free(batch);
    llama_sampler_free(smpl);
    return out;
}

} // namespace aimm
