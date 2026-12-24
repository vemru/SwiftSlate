#include <android/log.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <random>
#include <string>
#include <vector>

#include "llama.h"

namespace {

constexpr const char * kTag = "SwiftSlateOnDevice";

// Owner constraints: small context (1024-2048), capped output, <= 4 CPU threads.
constexpr int32_t kContextSize = 2048;
constexpr int32_t kBatchSize = 512;
constexpr int32_t kDefaultMaxTokens = 512;
constexpr int32_t kMinThreads = 2;
constexpr int32_t kMaxThreads = 4;
constexpr int32_t kThreadHeadroom = 2;

// Status byte prefixed to the returned jbyteArray payload (followed by standard UTF-8).
constexpr uint8_t kStatusOk = 0;
constexpr uint8_t kStatusTruncated = 1;
constexpr uint8_t kStatusTooLong = 2;
constexpr uint8_t kStatusCancelled = 3;
constexpr uint8_t kStatusNotLoaded = 4;
constexpr uint8_t kStatusError = 5;

std::mutex g_mutex;
bool g_backend_initialized = false;
llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
std::string g_loaded_path;
std::atomic<bool> g_cancel{false};

void log_callback(ggml_log_level level, const char * text, void *) {
    if (level >= GGML_LOG_LEVEL_ERROR) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s", text);
    } else if (level >= GGML_LOG_LEVEL_WARN) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "%s", text);
    }
}

bool abort_callback(void * data) {
    auto * flag = static_cast<std::atomic<bool> *>(data);
    return flag && flag->load(std::memory_order_relaxed);
}

int32_t pick_threads() {
    long cores = sysconf(_SC_NPROCESSORS_ONLN);
    int32_t target = cores > 0 ? static_cast<int32_t>(cores) - kThreadHeadroom : kMinThreads;
    return std::max(kMinThreads, std::min(kMaxThreads, target));
}

void unload_locked() {
    if (g_context) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_loaded_path.clear();
}

jbyteArray make_result(JNIEnv * env, uint8_t status, const std::string & payload) {
    jsize len = static_cast<jsize>(1 + payload.size());
    jbyteArray arr = env->NewByteArray(len);
    if (!arr) return nullptr;
    jbyte head = static_cast<jbyte>(status);
    env->SetByteArrayRegion(arr, 0, 1, &head);
    if (!payload.empty()) {
        env->SetByteArrayRegion(
            arr,
            1,
            static_cast<jsize>(payload.size()),
            reinterpret_cast<const jbyte *>(payload.data())
        );
    }
    return arr;
}

std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (!jstr) return {};
    const char * chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

std::string format_prompt(llama_model * model, const std::string & sys, const std::string & usr) {
    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl && tmpl[0] != '\0') {
        llama_chat_message msgs[2] = {
            {"system", sys.c_str()},
            {"user", usr.c_str()},
        };
        int32_t needed = llama_chat_apply_template(tmpl, msgs, 2, true, nullptr, 0);
        if (needed > 0) {
            std::string buf(static_cast<size_t>(needed) + 1, '\0');
            int32_t written = llama_chat_apply_template(
                tmpl, msgs, 2, true, buf.data(), static_cast<int32_t>(buf.size())
            );
            if (written > 0) {
                buf.resize(static_cast<size_t>(written));
                return buf;
            }
        }
    }
    // Fallback: ChatML, matching both SmolLM2-Instruct and Qwen2.5-Instruct.
    return "<|im_start|>system\n" + sys +
           "<|im_end|>\n<|im_start|>user\n" + usr +
           "<|im_end|>\n<|im_start|>assistant\n";
}

// Trim any trailing incomplete UTF-8 multi-byte sequence when stopping mid-token.
void trim_incomplete_utf8(std::string & s) {
    if (s.empty()) return;
    size_t i = s.size();
    while (i > 0 && (static_cast<uint8_t>(s[i - 1]) & 0xC0) == 0x80) {
        --i;
    }
    if (i == 0) {
        s.clear();
        return;
    }
    uint8_t lead = static_cast<uint8_t>(s[i - 1]);
    size_t expected = 1;
    if ((lead & 0xE0) == 0xC0) expected = 2;
    else if ((lead & 0xF0) == 0xE0) expected = 3;
    else if ((lead & 0xF8) == 0xF0) expected = 4;
    else if ((lead & 0x80) != 0) expected = 0;

    size_t have = s.size() - (i - 1);
    if (expected == 0 || have < expected) {
        s.resize(i - 1);
    }
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_musheer360_swiftslate_api_NativeOnDevice_isAvailable(JNIEnv *, jclass) {
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_musheer360_swiftslate_api_NativeOnDevice_nativeLoad(
    JNIEnv * env,
    jclass,
    jstring jmodel_path
) {
    const std::string model_path = jstring_to_utf8(env, jmodel_path);
    if (model_path.empty()) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model && g_context && g_loaded_path == model_path) {
        return JNI_TRUE;
    }

    unload_locked();

    if (!g_backend_initialized) {
        llama_log_set(log_callback, nullptr);
        llama_backend_init();
        g_backend_initialized = true;
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;

    llama_model * model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!model) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Failed to load model: %s", model_path.c_str());
        return JNI_FALSE;
    }

    const int32_t n_threads = pick_threads();
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = kContextSize;
    cparams.n_batch = kBatchSize;
    cparams.n_ubatch = kBatchSize;
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads;
    cparams.no_perf = true;
    cparams.abort_callback = abort_callback;
    cparams.abort_callback_data = &g_cancel;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Failed to init context for model");
        llama_model_free(model);
        return JNI_FALSE;
    }

    g_model = model;
    g_context = ctx;
    g_loaded_path = model_path;
    __android_log_print(ANDROID_LOG_INFO, kTag, "Loaded %s (ctx=%d, threads=%d)", model_path.c_str(), kContextSize, n_threads);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_musheer360_swiftslate_api_NativeOnDevice_nativeUnload(JNIEnv *, jclass) {
    g_cancel.store(true, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
    g_cancel.store(false, std::memory_order_relaxed);
    __android_log_print(ANDROID_LOG_INFO, kTag, "Model unloaded");
}

extern "C" JNIEXPORT void JNICALL
Java_com_musheer360_swiftslate_api_NativeOnDevice_nativeCancel(JNIEnv *, jclass) {
    g_cancel.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_musheer360_swiftslate_api_NativeOnDevice_nativeGenerate(
    JNIEnv * env,
    jclass,
    jstring jsystem_prompt,
    jstring juser_text,
    jfloat temperature,
    jint max_tokens
) {
    const std::string sys = jstring_to_utf8(env, jsystem_prompt);
    const std::string usr = jstring_to_utf8(env, juser_text);
    const int32_t token_cap = std::max(1, std::min(kDefaultMaxTokens, static_cast<int32_t>(max_tokens)));

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_context) {
        return make_result(env, kStatusNotLoaded, "Model not loaded");
    }

    g_cancel.store(false, std::memory_order_relaxed);

    const std::string prompt = format_prompt(g_model, sys, usr);
    const llama_vocab * vocab = llama_model_get_vocab(g_model);

    int32_t n_prompt = -llama_tokenize(
        vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, false, true
    );
    if (n_prompt <= 0) {
        return make_result(env, kStatusError, "Tokenization failed");
    }
    if (n_prompt > kContextSize - token_cap) {
        return make_result(env, kStatusTooLong, "Input exceeds context window");
    }

    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt));
    int32_t tokenized = llama_tokenize(
        vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
        tokens.data(), n_prompt, false, true
    );
    if (tokenized < 0) {
        return make_result(env, kStatusError, "Tokenization failed");
    }
    tokens.resize(static_cast<size_t>(tokenized));

    llama_memory_clear(llama_get_memory(g_context), false);

    llama_batch_ext * batch = llama_batch_ext_init(g_context);
    if (!batch) {
        return make_result(env, kStatusError, "Batch allocation failed");
    }

    // Prefill prompt in chunks of kBatchSize.
    llama_pos pos = 0;
    for (size_t offset = 0; offset < tokens.size(); offset += kBatchSize) {
        if (g_cancel.load(std::memory_order_relaxed)) {
            llama_batch_ext_free(batch);
            return make_result(env, kStatusCancelled, "Cancelled");
        }
        llama_batch_ext_clear(batch);
        size_t chunk = std::min(static_cast<size_t>(kBatchSize), tokens.size() - offset);
        for (size_t i = 0; i < chunk; ++i) {
            int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[offset + i]);
            if (idx < 0) {
                llama_batch_ext_free(batch);
                return make_result(env, kStatusError, "Batch add failed");
            }
            llama_pos p = pos + static_cast<llama_pos>(i);
            llama_batch_ext_set_pos(batch, idx, &p);
            const bool want_logits = (offset + i + 1 == tokens.size());
            llama_batch_ext_set_output_logits(batch, idx, want_logits);
        }
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            llama_batch_ext_free(batch);
            if (g_cancel.load(std::memory_order_relaxed)) {
                return make_result(env, kStatusCancelled, "Cancelled");
            }
            return make_result(env, kStatusError, "Prefill failed");
        }
        pos += static_cast<llama_pos>(chunk);
    }

    auto * sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        std::random_device rd;
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(rd()));
    }

    std::string output;
    output.reserve(512);
    char piece_buf[256];
    bool truncated = false;
    bool cancelled = false;
    bool failed = false;

    for (int32_t generated = 0; generated < token_cap; ++generated) {
        if (g_cancel.load(std::memory_order_relaxed)) {
            cancelled = true;
            break;
        }
        llama_token next = llama_sampler_sample(sampler, g_context, -1);
        if (llama_vocab_is_eog(vocab, next)) {
            break;
        }
        int32_t n = llama_token_to_piece(vocab, next, piece_buf, sizeof(piece_buf), 0, false);
        if (n > 0) {
            output.append(piece_buf, static_cast<size_t>(n));
        } else if (n < 0) {
            std::string large(static_cast<size_t>(-n), '\0');
            int32_t n2 = llama_token_to_piece(vocab, next, large.data(), static_cast<int32_t>(large.size()), 0, false);
            if (n2 > 0) {
                output.append(large.data(), static_cast<size_t>(n2));
            }
        }

        if (generated + 1 == token_cap) {
            truncated = true;
            break;
        }

        llama_batch_ext_clear(batch);
        int32_t idx = llama_batch_ext_add_token(batch, 0, next);
        if (idx < 0) {
            failed = true;
            break;
        }
        llama_batch_ext_set_pos(batch, idx, &pos);
        llama_batch_ext_set_output_logits(batch, idx, true);
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            if (g_cancel.load(std::memory_order_relaxed)) {
                cancelled = true;
            } else {
                failed = true;
            }
            break;
        }
        ++pos;
    }

    llama_sampler_free(sampler);
    llama_batch_ext_free(batch);

    if (cancelled) return make_result(env, kStatusCancelled, "Cancelled");
    if (failed) return make_result(env, kStatusError, "Decode failed");

    trim_incomplete_utf8(output);
    return make_result(env, truncated ? kStatusTruncated : kStatusOk, output);
}
