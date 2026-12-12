// Qwen3-ASR on the Snapdragon's neural processor (Hexagon NPU), for the final pass.
//
// The Hexagon backend aborts the process instead of falling back when the NPU can't
// be used, so nothing here may run before NpuGate (Kotlin) has said yes. dspArch() is
// the exception: it only asks the driver which NPU this is.

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <cstdlib>
#include <exception>
#include <memory>
#include <string>

#include "ggml-backend.h"
#include "ggml-backend-impl.h"
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

namespace {

constexpr const char * kTag = "VoicePadNPU";
constexpr int kCdspDomainId = 3;

// 50 s of audio is ~650 positions; the rest is room for the text.
constexpr uint32_t kContextTokens = 2048;
constexpr uint32_t kBatchTokens = 1024;
constexpr int kMaxReplyTokens = 600;

struct AsrHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    mtmd_context * audio = nullptr;
    llama_sampler * sampler = nullptr;

    ~AsrHandle() {
        if (sampler) llama_sampler_free(sampler);
        if (audio) mtmd_free(audio);
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

std::string to_std(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * p = env->GetStringUTFChars(s, nullptr);
    if (!p) return {};
    std::string out(p);
    env->ReleaseStringUTFChars(s, p);
    return out;
}

// Never closed: ggml keeps pointers into it once registered.
void * hexagon_lib(const std::string & native_lib_dir) {
    static void * lib = nullptr;
    if (!lib) {
        lib = dlopen((native_lib_dir + "/libggml-hexagon.so").c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!lib) __android_log_print(ANDROID_LOG_INFO, kTag, "no Hexagon backend (%s)", dlerror());
    }
    return lib;
}

// Registers the Hexagon backend and returns its device, or null. ggml's own loader
// skips this library (built with GGML_BACKEND_DL=OFF, it has no ggml_backend_init),
// which is what we want: it's only ever registered on a phone NpuGate approved.
ggml_backend_dev_t register_npu(const std::string & native_lib_dir, const std::string & skel_dir) {
    if (ggml_backend_dev_t dev = ggml_backend_dev_by_name("HTP0")) return dev;
    void * lib = hexagon_lib(native_lib_dir);
    if (!lib) return nullptr;

    // Both are read once, while registering or opening the first session.
    setenv("GGML_HEXAGON_LIBHTP_DIR", skel_dir.c_str(), 1);
    // The audio encoder's one REPEAT (its position embeddings) makes the NPU backend
    // abort, so the CPU does that operation. See hexagon/README.md.
    setenv("GGML_HEXAGON_OPFILTER", "REPEAT", 1);

    using reg_fn = ggml_backend_reg_t (*)();
    auto make = reinterpret_cast<reg_fn>(dlsym(lib, "ggml_backend_hexagon_reg"));
    ggml_backend_reg_t reg = make ? make() : nullptr;
    if (!reg || reg->api_version != GGML_BACKEND_API_VERSION) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "the Hexagon backend doesn't match this build");
        return nullptr;
    }
    ggml_backend_register(reg);
    return ggml_backend_dev_by_name("HTP0");
}

}  // namespace

extern "C" {

// The NPU's generation (81 for v81), or -1. Opens no session, so it can't abort.
JNIEXPORT jint JNICALL
Java_com_voicepad_app_transcription_NpuAsrJni_dspArch(JNIEnv * env, jclass, jstring native_lib_dir) {
    void * lib = hexagon_lib(to_std(env, native_lib_dir));
    if (!lib) return -1;
    auto init = reinterpret_cast<int (*)()>(dlsym(lib, "htpdrv_init"));
    auto arch_of = reinterpret_cast<int (*)(int, int *)>(dlsym(lib, "htpdrv_get_arch"));
    int arch = 0;
    if (!init || !arch_of || init() != 0 || arch_of(kCdspDomainId, &arch) != 0 || arch <= 0) return -1;
    return arch;
}

// Loads both halves of the model onto the NPU. 0 on failure.
JNIEXPORT jlong JNICALL
Java_com_voicepad_app_transcription_NpuAsrJni_create(
    JNIEnv * env, jclass, jstring native_lib_dir, jstring skel_dir, jstring text_model, jstring audio_model,
    jint threads) {
    try {
        ggml_backend_dev_t npu = register_npu(to_std(env, native_lib_dir), to_std(env, skel_dir));
        if (!npu) return 0;
        auto h = std::make_unique<AsrHandle>();

        ggml_backend_dev_t devices[2] = {npu, nullptr};
        llama_model_params mp = llama_model_default_params();
        mp.devices = devices;
        mp.n_gpu_layers = -1;
        h->model = llama_model_load_from_file(to_std(env, text_model).c_str(), mp);
        if (!h->model) return 0;

        llama_context_params cp = llama_context_default_params();
        cp.n_ctx = kContextTokens;
        cp.n_batch = kBatchTokens;
        cp.n_threads = threads;
        cp.n_threads_batch = threads;
        h->ctx = llama_init_from_model(h->model, cp);
        if (!h->ctx) return 0;

        mtmd_context_params ap = mtmd_context_params_default();
        ap.use_gpu = true;
        ap.device = npu;
        ap.n_threads = threads;
        ap.print_timings = false;
        h->audio = mtmd_init_from_file(to_std(env, audio_model).c_str(), h->model, ap);
        if (!h->audio || !mtmd_support_audio(h->audio)) return 0;

        h->sampler = llama_sampler_init_greedy();
        return reinterpret_cast<jlong>(h.release());
    } catch (const std::exception & e) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "load failed: %s", e.what());
        return 0;
    }
}

// The model's raw reply ("language English<asr_text>…") to 16 kHz mono samples, as
// UTF-8 bytes, or null on failure or once [stop] (an AtomicBoolean, or null) is true:
// checked between steps, the longest being one stretch of audio. Each call starts from
// an empty context.
JNIEXPORT jbyteArray JNICALL
Java_com_voicepad_app_transcription_NpuAsrJni_transcribe(
    JNIEnv * env, jclass, jlong handle, jfloatArray samples, jobject stop) {
    auto * h = reinterpret_cast<AsrHandle *>(handle);
    if (!h || !samples) return nullptr;
    jmethodID get = stop ? env->GetMethodID(env->GetObjectClass(stop), "get", "()Z") : nullptr;
    const auto stopped = [&] { return get && env->CallBooleanMethod(stop, get) == JNI_TRUE; };
    try {
        std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> clip(nullptr, mtmd_bitmap_free);
        {
            jfloat * pcm = env->GetFloatArrayElements(samples, nullptr);
            if (!pcm) return nullptr;
            clip.reset(mtmd_bitmap_init_from_audio(static_cast<size_t>(env->GetArrayLength(samples)), pcm));
            env->ReleaseFloatArrayElements(samples, pcm, JNI_ABORT);
        }
        if (!clip) return nullptr;

        const std::string prompt = std::string("<|im_start|>system\n<|im_end|>\n<|im_start|>user\n") +
            mtmd_default_marker() + "<|im_end|>\n<|im_start|>assistant\n";
        mtmd_input_text text{};
        text.text = prompt.c_str();
        text.text_len = prompt.size();
        text.add_special = false;
        text.parse_special = true;
        const mtmd_bitmap * clips[1] = {clip.get()};
        std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)> chunks(
            mtmd_input_chunks_init(), mtmd_input_chunks_free);
        if (mtmd_tokenize(h->audio, chunks.get(), &text, clips, 1) != 0) return nullptr;

        llama_memory_clear(llama_get_memory(h->ctx), true);
        llama_pos past = 0;
        const size_t n_chunks = mtmd_input_chunks_size(chunks.get());
        for (size_t i = 0; i < n_chunks; i++) {
            if (stopped()) return nullptr;
            if (mtmd_helper_eval_chunk_single(
                    h->audio, h->ctx, mtmd_input_chunks_get(chunks.get(), i), past, 0, kBatchTokens, i + 1 == n_chunks,
                    &past) != 0) {
                return nullptr;
            }
        }

        const llama_vocab * vocab = llama_model_get_vocab(h->model);
        const int room = static_cast<int>(llama_n_ctx(h->ctx)) - static_cast<int>(past) - 1;
        std::string out;
        for (int i = 0; i < kMaxReplyTokens && i < room; i++) {
            if (stopped()) return nullptr;
            llama_token token = llama_sampler_sample(h->sampler, h->ctx, -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            char piece[256];
            const int n = llama_token_to_piece(vocab, token, piece, sizeof piece, 0, true);
            if (n > 0) out.append(piece, n);
            if (llama_decode(h->ctx, llama_batch_get_one(&token, 1)) != 0) return nullptr;
        }

        jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
        if (!result) return nullptr;
        env->SetByteArrayRegion(
            result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
        return result;
    } catch (const std::exception & e) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "transcribe failed: %s", e.what());
        return nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_voicepad_app_transcription_NpuAsrJni_release(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<AsrHandle *>(handle);
}

}  // extern "C"
