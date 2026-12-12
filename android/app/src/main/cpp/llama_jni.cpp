#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

namespace {

// Context window per call. Each call starts from an empty KV cache, so this
// only has to hold one prompt plus its reply.
constexpr uint32_t kContextTokens = 4096;
constexpr uint32_t kBatchTokens = 512;

struct LlmHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    llama_sampler * sampler = nullptr;
    int32_t threads = 4;
};

std::once_flag g_backend_once;
bool g_has_cpu = false;

// llama.cpp's own messages go to logcat (tag VoicePadLLM); the latest
// warning/error is kept so a failed load can say why.
std::mutex g_log_mutex;
std::string g_last_error;

void log_to_android(ggml_log_level level, const char * text, void *) {
    int prio = ANDROID_LOG_DEBUG;
    if (level == GGML_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_INFO) prio = ANDROID_LOG_INFO;
    __android_log_write(prio, "VoicePadLLM", text);
    if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        g_last_error = text;
        while (!g_last_error.empty() && (g_last_error.back() == '\n' || g_last_error.back() == ' ')) g_last_error.pop_back();
    }
}

std::string to_std(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * p = env->GetStringUTFChars(s, nullptr);
    if (!p) return {};
    std::string out(p);
    env->ReleaseStringUTFChars(s, p);
    return out;
}

// Formats the messages with the model's own chat template, falling back to
// plain text when the model has none (or llama.cpp doesn't know it). Two turns
// are sent: the transcript, then the one worked example that shows a small
// model what "edit this" looks like (empty: no example).
std::string format_prompt(
    const llama_model * model, const std::string & system,
    const std::string & example_in, const std::string & example_out,
    const std::string & example2_in, const std::string & example2_out,
    const std::string & user, bool no_thinking) {
    std::vector<llama_chat_message> chat;
    std::string example_in_c = example_in, example_out_c = example_out;
    std::string example2_in_c = example2_in, example2_out_c = example2_out;
    chat.push_back({"system", system.c_str()});
    if (!example_in.empty() && !example_out.empty()) {
        chat.push_back({"user", example_in_c.c_str()});
        chat.push_back({"assistant", example_out_c.c_str()});
    }
    // A second example whose answer is "nothing here" is what stops a model listing the
    // furniture. Measured: worth +4 items on Gemma 4 E4B and +4 on Qwen 3.5 2B.
    if (!example2_in.empty() && !example2_out.empty()) {
        chat.push_back({"user", example2_in_c.c_str()});
        chat.push_back({"assistant", example2_out_c.c_str()});
    }
    chat.push_back({"user", user.c_str()});

    const char * tmpl = llama_model_chat_template(model, nullptr);
    __android_log_print(ANDROID_LOG_INFO, "VoicePadLLM", "chat template: %s", tmpl ? tmpl : "(none)");
    if (tmpl) {
        size_t total = system.size() + example_in.size() + example_out.size() +
            example2_in.size() + example2_out.size() + user.size();
        std::vector<char> buf(2 * total + 1024);
        int32_t n = llama_chat_apply_template(
            tmpl, chat.data(), static_cast<int32_t>(chat.size()), true, buf.data(), static_cast<int32_t>(buf.size()));
        if (n > static_cast<int32_t>(buf.size())) {
            buf.resize(n);
            n = llama_chat_apply_template(
                tmpl, chat.data(), static_cast<int32_t>(chat.size()), true, buf.data(), static_cast<int32_t>(buf.size()));
        }
        if (n > 0 && n <= static_cast<int32_t>(buf.size())) {
            std::string out(buf.data(), n);
            // A model that thinks out loud would spend the whole reply there: close the
            // thought before it opens, so the answer comes straight out.
            if (no_thinking) {
                __android_log_print(ANDROID_LOG_INFO, "VoicePadLLM", "prefilling </think> (%zu chars)", out.size());
                out += "</think>\n\n";
            }
            return out;
        }
    }
    // Which path this took decides whether the model sees a chat or a run-on text:
    // a fallback here looks exactly like "the model ignores the instruction".
    __android_log_print(ANDROID_LOG_WARN, "VoicePadLLM", "chat template not applied, sending plain text");
    std::string plain = system;
    if (!example_in.empty()) plain += "\n\n" + example_in + "\n\n" + example_out;
    return plain + "\n\n" + user + "\n\n";
}

bool tokenize(const llama_vocab * vocab, const std::string & text, std::vector<llama_token> & out) {
    const auto len = static_cast<int32_t>(text.size());
    int32_t n = llama_tokenize(vocab, text.data(), len, nullptr, 0, true, true);
    if (n == INT32_MIN) return false;
    if (n < 0) n = -n;
    out.resize(n);
    if (n == 0) return true;
    if (llama_tokenize(vocab, text.data(), len, out.data(), n, true, true) != n) return false;
    // Templates that spell out BOS themselves (e.g. Gemma) plus add_special
    // would give two; keep one.
    const llama_token bos = llama_vocab_bos(vocab);
    if (out.size() >= 2 && out[0] == bos && out[1] == bos) out.erase(out.begin());
    return true;
}

// Where streamed tokens go while the model is writing.
struct StreamSink {
    JNIEnv * env = nullptr;
    jobject callback = nullptr;
    jmethodID on_bytes = nullptr;
    jmethodID is_cancelled = nullptr;
};

// Runs [prompt] through the model, appending the reply to [out]. When [sink]
// is set, each token's raw bytes are handed to the Java callback as they are
// produced, and sampling stops as soon as the callback says it was cancelled
// (what was written so far is kept).
// A context of its own for one request. Reusing one and clearing its memory leaves
// state behind on hybrid models (LFM2 keeps convolution state that llama_memory_clear
// does not reset), and that shows up as replies that continue the prompt instead of
// answering it. A fresh context costs a few dozen milliseconds and is always clean.
llama_context * new_context(const llama_model * model, int32_t threads) {
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = kContextTokens;
    cp.n_batch = kBatchTokens;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    return llama_init_from_model(const_cast<llama_model *>(model), cp);
}

// Greedy sampling, constrained to [grammar] (GBNF, start symbol "root") when one is
// given: small models drift out of any format they are only asked for, and a grammar
// makes every reply parse. Null when the grammar doesn't parse.
llama_sampler * new_sampler(const llama_vocab * vocab, const std::string * grammar) {
    if (!grammar || grammar->empty()) return llama_sampler_init_greedy();
    llama_sampler * g = llama_sampler_init_grammar(vocab, grammar->c_str(), "root");
    if (!g) {
        __android_log_print(ANDROID_LOG_ERROR, "VoicePadLLM", "grammar did not parse");
        return nullptr;
    }
    llama_sampler * chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chain, g);
    llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    return chain;
}

bool generate(
    JNIEnv * env, LlmHandle * h, const std::string & prompt, int32_t max_tokens,
    StreamSink * sink, std::string & out, const std::string * grammar = nullptr) {
    const llama_vocab * vocab = llama_model_get_vocab(h->model);

    std::vector<llama_token> tokens;
    if (!tokenize(vocab, prompt, tokens) || tokens.empty()) return false;

    llama_context * ctx = new_context(h->model, h->threads);
    llama_sampler * sampler = new_sampler(vocab, grammar);
    if (!ctx || !sampler) {
        if (ctx) llama_free(ctx);
        if (sampler) llama_sampler_free(sampler);
        return false;
    }

    const auto n_prompt = static_cast<int32_t>(tokens.size());
    const auto n_ctx = static_cast<int32_t>(llama_n_ctx(ctx));
    // Leave room for at least a short reply; longer prompts are refused so
    // the caller types the original text instead.
    if (n_prompt + 16 > n_ctx) {
        llama_sampler_free(sampler);
        llama_free(ctx);
        return false;
    }
    const int32_t budget = std::min<int32_t>(max_tokens, n_ctx - n_prompt);

    // Feed the prompt in n_batch-sized chunks (llama_decode rejects more).
    const auto n_batch = static_cast<int32_t>(llama_n_batch(ctx));
    for (int32_t i = 0; i < n_prompt; i += n_batch) {
        const int32_t n = std::min(n_batch, n_prompt - i);
        if (llama_decode(ctx, llama_batch_get_one(tokens.data() + i, n)) != 0) {
            llama_sampler_free(sampler);
            llama_free(ctx);
            return false;
        }
    }

    char piece[256];
    for (int32_t i = 0; i < budget; i++) {
        llama_token id = llama_sampler_sample(sampler, ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;

        const int32_t np = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, false);
        if (np > 0) {
            out.append(piece, std::min<int32_t>(np, sizeof(piece)));
            if (sink) {
                jbyteArray bytes = env->NewByteArray(np);
                if (!bytes) return false;
                env->SetByteArrayRegion(bytes, 0, np, reinterpret_cast<const jbyte *>(piece));
                env->CallVoidMethod(sink->callback, sink->on_bytes, bytes);
                env->DeleteLocalRef(bytes);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    return false;
                }
                // Every few tokens, so a live view can stop an out-of-date rewrite.
                // Reported as a failure, never as a finished reply: a half-written
                // rewrite is not an answer, and must not be cached or saved.
                if ((i & 3) == 3 && env->CallBooleanMethod(sink->callback, sink->is_cancelled)) {
                    llama_sampler_free(sampler);
                    llama_free(ctx);
                    return false;
                }
            }
        }

        if (llama_decode(ctx, llama_batch_get_one(&id, 1)) != 0) break;
    }
    llama_sampler_free(sampler);
    llama_free(ctx);
    return true;
}


}  // namespace

extern "C" {

// Loads ggml's CPU backend. It is built as separate per-CPU-feature
// libraries (GGML_BACKEND_DL + GGML_CPU_ALL_VARIANTS); the best one for this
// SoC is picked from the extracted native library directory. Without this
// no backend exists and every model load fails. Returns whether a CPU
// backend is available.
JNIEXPORT jboolean JNICALL
Java_com_voicepad_app_llm_LlamaJni_init(JNIEnv * env, jclass, jstring native_lib_dir) {
    const std::string dir = to_std(env, native_lib_dir);
    std::call_once(g_backend_once, [&dir] {
        llama_log_set(log_to_android, nullptr);
        __android_log_print(ANDROID_LOG_INFO, "VoicePadLLM", "Loading ggml backends from %s", dir.c_str());
        ggml_backend_load_all_from_path(dir.c_str());
        llama_backend_init();
        g_has_cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU) != nullptr;
    });
    return g_has_cpu ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_voicepad_app_llm_LlamaJni_lastError(JNIEnv * env, jclass) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_voicepad_app_llm_LlamaJni_create(JNIEnv * env, jclass, jstring path, jint threads) {
    if (!g_has_cpu) return 0;

    const std::string p = to_std(env, path);
    if (p.empty()) return 0;

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;  // CPU-only for now.
    // Said explicitly: once the final pass has registered the NPU, llama.cpp would
    // otherwise pick it as a GPU and open a session for this model too.
    ggml_backend_dev_t no_devices[1] = {nullptr};
    mp.devices = no_devices;

    llama_model * model = llama_model_load_from_file(p.c_str(), mp);
    if (!model) return 0;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = kContextTokens;
    cp.n_batch = kBatchTokens;
    cp.n_ubatch = kBatchTokens;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;

    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }

    auto * h = new LlmHandle();
    h->model = model;
    h->ctx = ctx;
    h->threads = threads;
    h->sampler = llama_sampler_init_greedy();
    return reinterpret_cast<jlong>(h);
}

// Returns the reply as raw UTF-8 bytes (decoded on the Kotlin side, which
// tolerates a multi-byte character cut off by max_tokens), or null on failure.
JNIEXPORT jbyteArray JNICALL
Java_com_voicepad_app_llm_LlamaJni_complete(
    JNIEnv * env, jclass, jlong handle, jstring system, jstring example_in, jstring example_out,
    jstring user, jint max_tokens, jboolean no_thinking) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (!h || !h->model || !h->ctx || max_tokens <= 0) return nullptr;

    const std::string prompt = format_prompt(
        h->model, to_std(env, system), to_std(env, example_in), to_std(env, example_out), "", "",
        to_std(env, user), no_thinking == JNI_TRUE);
    std::string out;
    if (!generate(env, h, prompt, max_tokens, nullptr, out)) return nullptr;

    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    if (!result) return nullptr;
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
    return result;
}

// Same as complete(), but hands every token to [callback].onBytes(byte[]) while
// the model writes, and stops when [callback].isCancelled() turns true. Returns
// whether the run ended normally (a cancelled run is still a normal end).
JNIEXPORT jboolean JNICALL
Java_com_voicepad_app_llm_LlamaJni_completeStreaming(
    JNIEnv * env, jclass, jlong handle, jstring system, jstring example_in, jstring example_out,
    jstring user, jint max_tokens, jobject callback, jboolean no_thinking) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (!h || !h->model || !h->ctx || max_tokens <= 0 || !callback) return JNI_FALSE;

    jclass cls = env->GetObjectClass(callback);
    if (!cls) return JNI_FALSE;
    StreamSink sink;
    sink.env = env;
    sink.callback = callback;
    sink.on_bytes = env->GetMethodID(cls, "onBytes", "([B)V");
    sink.is_cancelled = env->GetMethodID(cls, "isCancelled", "()Z");
    env->DeleteLocalRef(cls);
    if (!sink.on_bytes || !sink.is_cancelled) return JNI_FALSE;

    const std::string prompt = format_prompt(
        h->model, to_std(env, system), to_std(env, example_in), to_std(env, example_out), "", "",
        to_std(env, user), no_thinking == JNI_TRUE);
    std::string out;
    return generate(env, h, prompt, max_tokens, &sink, out) ? JNI_TRUE : JNI_FALSE;
}

// Same as complete(), with every token constrained to the GBNF [grammar] (start
// symbol "root"). Null on failure, including a grammar that doesn't parse.
JNIEXPORT jbyteArray JNICALL
Java_com_voicepad_app_llm_LlamaJni_completeWithGrammar(
    JNIEnv * env, jclass, jlong handle, jstring system, jstring example_in, jstring example_out,
    jstring example2_in, jstring example2_out, jstring user, jint max_tokens, jstring grammar,
    jboolean no_thinking) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (!h || !h->model || !h->ctx || max_tokens <= 0) return nullptr;

    const std::string prompt = format_prompt(
        h->model, to_std(env, system), to_std(env, example_in), to_std(env, example_out),
        to_std(env, example2_in), to_std(env, example2_out), to_std(env, user),
        no_thinking == JNI_TRUE);
    const std::string rules = to_std(env, grammar);
    std::string out;
    if (!generate(env, h, prompt, max_tokens, nullptr, out, &rules)) return nullptr;

    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    if (!result) return nullptr;
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
    return result;
}


JNIEXPORT void JNICALL
Java_com_voicepad_app_llm_LlamaJni_release(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (!h) return;
    if (h->sampler) llama_sampler_free(h->sampler);
    if (h->ctx) llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

}  // extern "C"
