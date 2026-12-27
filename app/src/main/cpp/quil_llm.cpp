// Ponte JNI do llama.cpp. Roda SÓ no processo isolado do Quil (LlmSandboxService): o modelo é dado não confiável.
#include <jni.h>
#include <android/log.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <exception>
#include <stdexcept>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "quil-llm", __VA_ARGS__)

namespace {

struct Session {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    std::atomic<bool> cancel{false};
    std::atomic<int64_t> deadline{0};
    bool embeddings = false;
    int threads = 4;
    // O que está no cache do contexto agora: a próxima mensagem da conversa só processa o que mudou.
    std::vector<llama_token> past;
};

int64_t now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

void fail(JNIEnv *env, const char *message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}

std::string bytes_of(JNIEnv *env, jbyteArray array) {
    const jsize n = env->GetArrayLength(array);
    std::string out(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(array, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

jbyteArray array_of(JNIEnv *env, const std::string &s) {
    jbyteArray a = env->NewByteArray(static_cast<jsize>(s.size()));
    env->SetByteArrayRegion(a, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return a;
}

std::vector<llama_token> tokenize(const Session *s, const std::string &text) {
    const llama_vocab *vocab = llama_model_get_vocab(s->model);
    int n = -llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), nullptr, 0, true, true);
    if (n <= 0) return {};
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    const int written = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(), n, true, true);
    tokens.resize(written < 0 ? 0 : static_cast<size_t>(written));
    return tokens;
}

// Quantos bytes do começo formam caracteres UTF-8 completos (um pedaço de token pode cortar um caractere no meio).
size_t complete_utf8(const std::string &s) {
    size_t i = 0;
    while (i < s.size()) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        const size_t len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 1;
        if (i + len > s.size()) break;
        i += len;
    }
    return i;
}

bool should_stop(void *data) {
    auto *s = static_cast<Session *>(data);
    const int64_t d = s->deadline.load();
    return s->cancel.load() || (d > 0 && now_ms() > d);
}

bool decode(Session *s, std::vector<llama_token> &tokens) {
    const int batch = static_cast<int>(llama_n_batch(s->ctx));
    for (size_t at = 0; at < tokens.size(); at += batch) {
        // o abort_callback do llama.cpp só vale na CPU: na GPU o cancelamento é conferido entre os lotes do prompt
        if (should_stop(s)) return false;
        const int n = static_cast<int>(std::min<size_t>(batch, tokens.size() - at));
        llama_batch b = llama_batch_get_one(tokens.data() + at, n);
        if (llama_decode(s->ctx, b) != 0) return false;
    }
    return true;
}

// Escolhe o próximo token. A gramática só percorre o vocabulário inteiro quando a escolha livre a desobedece (o caro é isso).
llama_token sample(Session *s, llama_sampler *chain, llama_sampler *grammar) {
    if (!grammar) return llama_sampler_sample(chain, s->ctx, -1);
    const llama_vocab *vocab = llama_model_get_vocab(s->model);
    const int n = llama_vocab_n_tokens(vocab);
    const float *logits = llama_get_logits_ith(s->ctx, -1);
    if (!logits) throw std::runtime_error("sem logits");
    std::vector<llama_token_data> all(static_cast<size_t>(n));
    const auto pick = [&](bool strict) {
        for (int i = 0; i < n; i++) all[static_cast<size_t>(i)] = {i, logits[i], 0.0f};
        llama_token_data_array a = {all.data(), all.size(), -1, false};
        if (strict) llama_sampler_apply(grammar, &a);
        llama_sampler_apply(chain, &a);
        if (a.selected < 0 || std::isinf(a.data[a.selected].logit)) throw std::runtime_error("nenhuma continuação obedece à gramática");
        return a.data[a.selected].id;
    };
    llama_token token = pick(false);
    llama_token_data one = {token, 1.0f, 0.0f};
    llama_token_data_array check = {&one, 1, -1, false};
    llama_sampler_apply(grammar, &check);
    if (std::isinf(check.data[0].logit)) token = pick(true);
    llama_sampler_accept(chain, token);
    if (!llama_vocab_is_eog(vocab, token)) llama_sampler_accept(grammar, token);
    return token;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_init(JNIEnv *env, jobject, jstring libDir) {
    llama_log_set([](ggml_log_level level, const char *text, void *) {
        if (level >= GGML_LOG_LEVEL_WARN) LOG("%s", text);
    }, nullptr);
    const char *dir = env->GetStringUTFChars(libDir, nullptr);
    ggml_backend_load_all_from_path(dir);  // escolhe a variante de CPU compatível com este processador
    env->ReleaseStringUTFChars(libDir, dir);
    llama_backend_init();
    return env->NewStringUTF(llama_print_system_info());
}

// V5 Fase 2: backend Vulkan (libquilggmlvk.so, só nos 64 bits). Carregado só quando o app pede GPU: um driver que caia
// derruba este processo isolado, nunca o modo CPU de quem não pediu. Devolve JSON com as GPUs que o ggml enxergou.
JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_loadGpu(JNIEnv *env, jobject, jstring libDir) {
    static bool loaded = false;
    const char *dir = env->GetStringUTFChars(libDir, nullptr);
    std::string path = std::string(dir) + "/libquilggmlvk.so";
    env->ReleaseStringUTFChars(libDir, dir);
    if (!loaded) {
        if (access(path.c_str(), R_OK) != 0) return env->NewStringUTF("{\"available\":false,\"reason\":\"esta build não tem o backend Vulkan para esta arquitetura\"}");
        if (!ggml_backend_load(path.c_str())) return env->NewStringUTF("{\"available\":false,\"reason\":\"o backend Vulkan não carregou (driver sem os recursos exigidos)\"}");
        loaded = true;
    }
    std::string out = "{\"available\":";
    std::string list = "[";
    int gpus = 0;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        if (ggml_backend_dev_type(d) != GGML_BACKEND_DEVICE_TYPE_GPU && ggml_backend_dev_type(d) != GGML_BACKEND_DEVICE_TYPE_IGPU) continue;
        size_t free = 0, total = 0;
        ggml_backend_dev_memory(d, &free, &total);
        std::string desc;
        for (const char *p = ggml_backend_dev_description(d); p && *p; p++) if (*p >= 32 && *p < 127 && *p != '"' && *p != '\\') desc += *p;
        char item[512];
        snprintf(item, sizeof(item), "%s{\"name\":\"%s\",\"description\":\"%s\",\"memoryFree\":%zu,\"memoryTotal\":%zu}",
                 gpus ? "," : "", ggml_backend_dev_name(d), desc.c_str(), free, total);
        list += item;
        gpus++;
    }
    list += "]";
    out += gpus > 0 ? "true" : "false";
    out += ",\"devices\":" + list;
    if (gpus == 0) out += ",\"reason\":\"o Vulkan carregou mas não há GPU utilizável\"";
    out += "}";
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_load(JNIEnv *env, jobject, jint fd, jint nCtx, jint threads, jboolean embeddings, jint gpuLayers) {
    auto *s = new Session();
    s->embeddings = embeddings;
    s->threads = threads;
    static ggml_backend_dev_t cpu_only[1] = {nullptr};
    for (int attempt = 0; attempt < 2 && !s->model; attempt++) {
        const int copy = dup(fd);
        FILE *file = copy >= 0 ? fdopen(copy, "rb") : nullptr;
        if (!file) break;
        fseek(file, 0, SEEK_SET);
        llama_model_params mp = llama_model_default_params();
        // sem GPU pedida: lista de dispositivos vazia (nem pesos, nem cache, nem operações vão para a GPU)
        mp.n_gpu_layers = gpuLayers > 0 ? gpuLayers : 0;
        if (gpuLayers <= 0) mp.devices = cpu_only;
        mp.load_mode = attempt == 0 ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE;
        s->model = llama_model_load_from_file_ptr(file, mp);
        fclose(file);
    }
    if (!s->model) {
        delete s;
        fail(env, "o arquivo não é um modelo GGUF suportado ou falta memória");
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(nCtx);
    cp.n_batch = static_cast<uint32_t>(std::min(nCtx, 512));
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    cp.embeddings = embeddings;
    if (gpuLayers <= 0) cp.op_offload = false;
    cp.abort_callback = should_stop;
    cp.abort_callback_data = s;
    s->ctx = llama_init_from_model(s->model, cp);
    if (!s->ctx) {
        llama_model_free(s->model);
        delete s;
        fail(env, "não foi possível criar o contexto (memória insuficiente?)");
        return 0;
    }
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_describe(JNIEnv *env, jobject, jlong handle) {
    auto *s = reinterpret_cast<Session *>(handle);
    char desc[256] = {0};
    llama_model_desc(s->model, desc, sizeof(desc));
    std::string clean;
    for (const char *p = desc; *p; p++) if (*p >= 32 && *p < 127 && *p != '"' && *p != '\\') clean += *p;
    char json[640];
    snprintf(json, sizeof(json),
             "{\"description\":\"%s\",\"parameters\":%llu,\"sizeBytes\":%llu,\"embeddingSize\":%d,\"contextSize\":%u,\"hasChatTemplate\":%s}",
             clean.c_str(), static_cast<unsigned long long>(llama_model_n_params(s->model)),
             static_cast<unsigned long long>(llama_model_size(s->model)), llama_model_n_embd(s->model), llama_n_ctx(s->ctx),
             llama_model_chat_template(s->model, nullptr) ? "true" : "false");
    return env->NewStringUTF(json);
}

JNIEXPORT jintArray JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_tokenize(JNIEnv *env, jobject, jlong handle, jbyteArray text) {
    auto *s = reinterpret_cast<Session *>(handle);
    const std::vector<llama_token> tokens = tokenize(s, bytes_of(env, text));
    jintArray out = env->NewIntArray(static_cast<jsize>(tokens.size()));
    env->SetIntArrayRegion(out, 0, static_cast<jsize>(tokens.size()), reinterpret_cast<const jint *>(tokens.data()));
    return out;
}

// Monta o texto com o modelo de conversa do próprio arquivo (ou ChatML).
JNIEXPORT jbyteArray JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_chat(JNIEnv *env, jobject, jlong handle, jobjectArray roles, jobjectArray contents) {
    auto *s = reinterpret_cast<Session *>(handle);
    const jsize n = env->GetArrayLength(roles);
    std::vector<std::string> r, c;
    for (jsize i = 0; i < n; i++) {
        auto role = static_cast<jbyteArray>(env->GetObjectArrayElement(roles, i));
        auto content = static_cast<jbyteArray>(env->GetObjectArrayElement(contents, i));
        r.push_back(bytes_of(env, role));
        c.push_back(bytes_of(env, content));
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
    }
    std::vector<llama_chat_message> messages;
    size_t total = 1024;
    for (jsize i = 0; i < n; i++) {
        messages.push_back({r[i].c_str(), c[i].c_str()});
        total += (r[i].size() + c[i].size()) * 2 + 64;
    }
    std::vector<char> buffer(total);
    const char *tmpl = llama_model_chat_template(s->model, nullptr);
    int len = llama_chat_apply_template(tmpl, messages.data(), messages.size(), true, buffer.data(), static_cast<int32_t>(buffer.size()));
    if (len < 0) len = llama_chat_apply_template("chatml", messages.data(), messages.size(), true, buffer.data(), static_cast<int32_t>(buffer.size()));
    if (len < 0 || static_cast<size_t>(len) > buffer.size()) {
        fail(env, "não foi possível montar a conversa");
        return nullptr;
    }
    return array_of(env, std::string(buffer.data(), static_cast<size_t>(len)));
}

JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_generate(JNIEnv *env, jobject, jlong handle, jbyteArray prompt, jint maxTokens,
                                                                jfloat temperature, jfloat topP, jint topK, jint seed, jlong timeoutMs, jobject sink,
                                                                jbyteArray grammar, jfloat minP, jfloat repeatPenalty, jboolean reuse) {
    auto *s = reinterpret_cast<Session *>(handle);
    if (s->embeddings) {
        fail(env, "este modelo foi carregado só para embeddings");
        return nullptr;
    }
    jmethodID emit = env->GetMethodID(env->GetObjectClass(sink), "token", "([B)Z");
    std::vector<llama_token> tokens = tokenize(s, bytes_of(env, prompt));
    const int room = static_cast<int>(llama_n_ctx(s->ctx));
    if (tokens.empty() || static_cast<int>(tokens.size()) >= room) {
        fail(env, "o texto não cabe no contexto do modelo");
        return nullptr;
    }
    s->cancel = false;
    s->deadline = timeoutMs > 0 ? now_ms() + timeoutMs : 0;
    llama_memory_t memory = llama_get_memory(s->ctx);
    size_t keep = 0;
    if (reuse) while (keep < s->past.size() && keep + 1 < tokens.size() && s->past[keep] == tokens[keep]) keep++;
    // modelos recorrentes não sabem voltar a um ponto do meio: aí começa do zero
    if (keep > 0 && !llama_memory_seq_rm(memory, 0, static_cast<llama_pos>(keep), -1)) keep = 0;
    if (keep == 0) llama_memory_clear(memory, true);
    s->past.clear();

    llama_sampler *sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler *g = nullptr;
    if (grammar) {
        g = llama_sampler_init_grammar(llama_model_get_vocab(s->model), bytes_of(env, grammar).c_str(), "root");
        if (!g) {
            llama_sampler_free(sampler);
            llama_memory_clear(memory, true);
            fail(env, "a gramática não é GBNF válida (precisa de uma regra root)");
            return nullptr;
        }
    }
    if (repeatPenalty != 1.0f) llama_sampler_chain_add(sampler, llama_sampler_init_penalties(llama_vocab_n_tokens(llama_model_get_vocab(s->model)), 64, repeatPenalty, 0.0f, 0.0f));
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(topK));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(topP, 1));
        if (minP > 0.0f) llama_sampler_chain_add(sampler, llama_sampler_init_min_p(minP, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(seed < 0 ? LLAMA_DEFAULT_SEED : static_cast<uint32_t>(seed)));
    }

    const int64_t started = now_ms();
    const char *reason = "length";
    int64_t first = 0;
    int generated = 0;
    std::string pending;
    bool broken = false;
    std::vector<llama_token> fresh(tokens.begin() + static_cast<std::ptrdiff_t>(keep), tokens.end());
    if (!decode(s, fresh)) {
        reason = should_stop(s) ? "cancelled" : "error";
        broken = true;
    } else {
        s->past = tokens;
        const llama_vocab *vocab = llama_model_get_vocab(s->model);
        const int limit = std::min<int>(maxTokens, room - static_cast<int>(tokens.size()));
        while (generated < limit) {
            if (should_stop(s)) {
                reason = s->cancel.load() ? "cancelled" : "timeout";
                break;
            }
            llama_token token;
            try {
                token = sample(s, sampler, g);
            } catch (const std::exception &e) {  // a gramática ficou sem saída possível: não derruba o processo
                LOG("gramática: %s", e.what());
                reason = "grammar";
                break;
            }
            if (llama_vocab_is_eog(vocab, token)) {
                reason = "stop";
                break;
            }
            if (!first) first = now_ms();
            generated++;
            char piece[256];
            const int n = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
            if (n > 0) pending.append(piece, static_cast<size_t>(n));
            const size_t ready = complete_utf8(pending);
            if (ready > 0) {
                jbyteArray out = array_of(env, pending.substr(0, ready));
                const jboolean more = env->CallBooleanMethod(sink, emit, out);
                env->DeleteLocalRef(out);
                pending.erase(0, ready);
                if (env->ExceptionCheck() || !more) {
                    env->ExceptionClear();
                    reason = "cancelled";
                    break;
                }
            }
            std::vector<llama_token> next{token};
            if (generated < limit) {
                if (!decode(s, next)) {
                    reason = should_stop(s) ? "cancelled" : "error";
                    broken = true;
                    break;
                }
                s->past.push_back(token);
            }
        }
    }
    llama_sampler_free(sampler);
    if (g) llama_sampler_free(g);
    if (broken) {  // um lote interrompido deixa o cache num estado que não dá para aproveitar
        s->past.clear();
        llama_memory_clear(memory, true);
    }
    const int64_t end = now_ms();
    char json[384];
    snprintf(json, sizeof(json),
             "{\"finishReason\":\"%s\",\"promptTokens\":%zu,\"reusedTokens\":%zu,\"tokens\":%d,\"firstTokenMs\":%lld,\"totalMs\":%lld,\"tokensPerSecond\":%.2f}",
             reason, tokens.size(), keep, generated, static_cast<long long>(first ? first - started : 0), static_cast<long long>(end - started),
             generated > 1 && end > first ? (generated - 1) * 1000.0 / static_cast<double>(end - first) : 0.0);
    return env->NewStringUTF(json);
}

JNIEXPORT jfloatArray JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_embed(JNIEnv *env, jobject, jlong handle, jbyteArray text) {
    auto *s = reinterpret_cast<Session *>(handle);
    if (!s->embeddings) {
        fail(env, "carregue o modelo com embeddings: true");
        return nullptr;
    }
    std::vector<llama_token> tokens = tokenize(s, bytes_of(env, text));
    if (tokens.empty() || tokens.size() > llama_n_batch(s->ctx)) {
        fail(env, "o texto está vazio ou é maior que o lote do modelo (512 tokens)");
        return nullptr;
    }
    s->cancel = false;
    s->deadline = now_ms() + 120000;
    s->past.clear();
    llama_memory_clear(llama_get_memory(s->ctx), true);
    if (!decode(s, tokens)) {
        fail(env, "falha ao calcular o embedding");
        return nullptr;
    }
    const float *v = llama_pooling_type(s->ctx) == LLAMA_POOLING_TYPE_NONE ? llama_get_embeddings_ith(s->ctx, -1)
                                                                           : llama_get_embeddings_seq(s->ctx, 0);
    if (!v) {
        fail(env, "este modelo não produz embeddings");
        return nullptr;
    }
    const int n = llama_model_n_embd(s->model);
    double norm = 0;
    for (int i = 0; i < n; i++) norm += static_cast<double>(v[i]) * v[i];
    norm = std::sqrt(norm);
    std::vector<float> out(static_cast<size_t>(n));
    for (int i = 0; i < n; i++) out[i] = norm > 0 ? static_cast<float>(v[i] / norm) : 0.0f;
    jfloatArray result = env->NewFloatArray(n);
    env->SetFloatArrayRegion(result, 0, n, out.data());
    return result;
}

JNIEXPORT void JNICALL
Java_com_santiovox_quilproduction_runtime_LlamaNative_cancel(JNIEnv *, jobject, jlong handle) {
    reinterpret_cast<Session *>(handle)->cancel = true;
}

}  // extern "C"
