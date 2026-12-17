// JNI bridge between Claw Companion's agent and llama.cpp.
//
// One engine = one model + one context, used from one thread at a time (the agent's).
// A prompt comes in two parts: the prefix (rules and notes) and the suffix (this step).
// The prefix's evaluated state is kept, so a step whose prefix is the same as the last one
// only evaluates the suffix. The state is saved and restored as a whole (the model mixes
// attention and recurrent layers, whose state can't be cut back to a shorter prompt).

#include <jni.h>

#include <atomic>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "ClawLlm", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "ClawLlm", __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#define LOGW(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

namespace {

std::mutex g_error_mutex;
std::string g_error;

void set_error(const std::string & msg) {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    g_error = msg;
    LOGW("%s", msg.c_str());
}

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_batch_ext * batch = nullptr;
    std::string cached_prefix;
    std::vector<uint8_t> prefix_state;
    int32_t n_prefix = 0;
    std::atomic<bool> abort{false};
    // stats of the last generate: tokens in (evaluated), tokens out, prefix reused
    int32_t last_in = 0, last_out = 0, last_reused = 0;
    int64_t last_prompt_ms = 0, last_gen_ms = 0;
};

bool abort_cb(void * data) {
    return static_cast<Engine *>(data)->abort.load();
}

void log_cb(ggml_log_level level, const char * text, void *) {
    if (level < GGML_LOG_LEVEL_WARN) return;
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_WARN, "llama", "%s", text);
#else
    fputs(text, stderr);
#endif
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text) {
    int32_t n = -llama_tokenize(vocab, text.data(), (int32_t) text.size(), nullptr, 0, false, true);
    std::vector<llama_token> out(n > 0 ? n : 0);
    if (n > 0) {
        llama_tokenize(vocab, text.data(), (int32_t) text.size(), out.data(), n, false, true);
    }
    return out;
}

// Evaluates tokens at positions pos.. in chunks of n_batch; logits only for the very last token if wanted.
bool eval(Engine & e, const std::vector<llama_token> & toks, int32_t pos, bool want_last) {
    const int32_t n_batch = (int32_t) llama_n_batch(e.ctx);
    for (size_t i = 0; i < toks.size(); i += n_batch) {
        const size_t end = std::min(toks.size(), i + (size_t) n_batch);
        llama_batch_ext_clear(e.batch);
        for (size_t j = i; j < end; ++j) {
            const int32_t idx = llama_batch_ext_add_token(e.batch, 0, toks[j]);
            if (idx < 0) { set_error("Batch error " + std::to_string(idx)); return false; }
            const llama_pos p = pos + (llama_pos) j;
            llama_batch_ext_set_pos(e.batch, idx, &p);
            if (want_last && j + 1 == toks.size()) llama_batch_ext_set_output_logits(e.batch, idx, true);
        }
        const int32_t rc = llama_process(e.ctx, LLAMA_PROCESS_TYPE_DECODE, e.batch);
        if (rc != 0) {
            set_error(e.abort.load() ? "Stopped" : "Decode failed (" + std::to_string(rc) + ")");
            return false;
        }
    }
    return true;
}

std::string from_bytes(JNIEnv * env, jbyteArray arr) {
    if (!arr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string s((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray((jsize) s.size());
    if (arr && !s.empty()) env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return arr;
}

int64_t now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_ai_openclaw_companion_agent_llm_LlamaNative_nativeInit(JNIEnv *, jclass) {
    llama_log_set(log_cb, nullptr);
    llama_backend_init();
}

JNIEXPORT jstring JNICALL
Java_ai_openclaw_companion_agent_llm_LlamaNative_nativeLastError(JNIEnv * env, jclass) {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    return env->NewStringUTF(g_error.c_str());
}

JNIEXPORT jlong JNICALL
Java_ai_openclaw_companion_agent_llm_LlamaNative_nativeLoad(JNIEnv * env, jclass, jbyteArray jpath, jint n_ctx, jint n_threads) {
    const std::string path = from_bytes(env, jpath);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) { set_error("Couldn't load the model file " + path); return 0; }

    auto * e = new Engine();
    e->model = model;
    e->vocab = llama_model_get_vocab(model);

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_seq_max = 1;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.no_perf = true;
    e->ctx = llama_init_from_model(model, cp);
    if (!e->ctx) {
        set_error("Couldn't create a context (not enough memory?)");
        llama_model_free(model);
        delete e;
        return 0;
    }
    llama_set_abort_callback(e->ctx, abort_cb, e);
    e->batch = llama_batch_ext_init(e->ctx);
    char desc[256] = {0};
    llama_model_desc(model, desc, sizeof(desc));
    LOGI("Loaded %s, ctx %d, threads %d", desc, n_ctx, n_threads);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT void JNICALL
Java_ai_openclaw_companion_agent_llm_LlamaNative_nativeAbort(JNIEnv *, jclass, jlong handle) {
    if (handle) reinterpret_cast<Engine *>(handle)->abort.store(true);
}

JNIEXPORT void JNICALL
Java_ai_openclaw_companion_agent_llm_LlamaNative_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (!e) return;
    if (e->batch) llama_batch_ext_free(e->batch);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

// Returns {tokens evaluated, tokens generated, prefix reused (0/1), prompt ms, generate ms}.
JNIEXPORT jlongArray JNICALL
Java_ai_openclaw_companion_agent_llm_LlamaNative_nativeLastStats(JNIEnv * env, jclass, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    jlong v[5] = {0, 0, 0, 0, 0};
    if (e) { v[0] = e->last_in; v[1] = e->last_out; v[2] = e->last_reused; v[3] = e->last_prompt_ms; v[4] = e->last_gen_ms; }
    jlongArray arr = env->NewLongArray(5);
    env->SetLongArrayRegion(arr, 0, 5, v);
    return arr;
}

// prefix, suffix and grammar are UTF-8 bytes. Returns the reply as UTF-8 bytes, or null on error.
JNIEXPORT jbyteArray JNICALL
Java_ai_openclaw_companion_agent_llm_LlamaNative_nativeGenerate(
        JNIEnv * env, jclass, jlong handle, jbyteArray jprefix, jbyteArray jsuffix, jbyteArray jgrammar,
        jint max_tokens, jfloat temperature, jint top_k, jint seed) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (!e) { set_error("No model loaded"); return nullptr; }
    e->abort.store(false);
    e->last_in = e->last_out = e->last_reused = 0;
    const int64_t t0 = now_ms();

    const std::string prefix = from_bytes(env, jprefix);
    const std::string suffix = from_bytes(env, jsuffix);
    const std::string grammar = from_bytes(env, jgrammar);
    const int32_t n_ctx = (int32_t) llama_n_ctx(e->ctx);
    llama_memory_t mem = llama_get_memory(e->ctx);

    // 1. The prefix: restore its saved state, or evaluate it and save the state.
    bool restored = false;
    if (!prefix.empty() && prefix == e->cached_prefix && !e->prefix_state.empty()) {
        llama_memory_clear(mem, true);
        restored = llama_state_seq_set_data(e->ctx, e->prefix_state.data(), e->prefix_state.size(), 0) > 0;
        if (!restored) LOGW("Prefix state didn't restore; evaluating it again");
    }
    if (!restored) {
        llama_memory_clear(mem, true);
        e->cached_prefix.clear();
        e->prefix_state.clear();
        e->n_prefix = 0;
        const auto toks = tokenize(e->vocab, prefix);
        if ((int32_t) toks.size() >= n_ctx) { set_error("The rules and notes are too long for the context"); return nullptr; }
        if (!toks.empty()) {
            if (!eval(*e, toks, 0, false)) return nullptr;
            const size_t size = llama_state_seq_get_size(e->ctx, 0);
            e->prefix_state.resize(size);
            if (llama_state_seq_get_data(e->ctx, e->prefix_state.data(), size, 0) == size) {
                e->cached_prefix = prefix;
            } else {
                e->prefix_state.clear();
            }
        }
        e->n_prefix = (int32_t) toks.size();
        e->last_in += (int32_t) toks.size();
    }
    e->last_reused = restored ? 1 : 0;

    // 2. This step.
    const auto stoks = tokenize(e->vocab, suffix);
    if (stoks.empty()) { set_error("Empty prompt"); return nullptr; }
    if (e->n_prefix + (int32_t) stoks.size() + max_tokens > n_ctx) {
        set_error("The prompt is too long: " + std::to_string(e->n_prefix + stoks.size()) + " tokens for a context of " + std::to_string(n_ctx));
        return nullptr;
    }
    if (!eval(*e, stoks, e->n_prefix, true)) return nullptr;
    e->last_in += (int32_t) stoks.size();
    const int64_t t1 = now_ms();
    e->last_prompt_ms = t1 - t0;

    // 3. Sample the reply, held to the grammar.
    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    sp.no_perf = true;
    llama_sampler * smpl = llama_sampler_chain_init(sp);
    if (!grammar.empty()) {
        llama_sampler * g = llama_sampler_init_grammar(e->vocab, grammar.c_str(), "root");
        if (!g) { llama_sampler_free(smpl); set_error("The action grammar didn't parse"); return nullptr; }
        llama_sampler_chain_add(smpl, g);
    }
    if (temperature > 0.0f) {
        if (top_k > 0) llama_sampler_chain_add(smpl, llama_sampler_init_top_k(top_k));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist((uint32_t) seed));
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    }

    std::string out;
    int32_t pos = e->n_prefix + (int32_t) stoks.size();
    bool ok = true;
    for (int32_t i = 0; i < max_tokens; ++i) {
        if (e->abort.load()) { set_error("Stopped"); ok = false; break; }
        const llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, tok)) break;
        char buf[256];
        const int32_t n = llama_token_to_piece(e->vocab, tok, buf, sizeof(buf), 0, false);
        if (n > 0) out.append(buf, (size_t) n);
        e->last_out++;
        const std::vector<llama_token> one{tok};
        if (!eval(*e, one, pos, true)) { ok = false; break; }
        pos++;
    }
    llama_sampler_free(smpl);
    e->last_gen_ms = now_ms() - t1;
    if (!ok) return nullptr;
    return to_bytes(env, out);
}

} // extern "C"
