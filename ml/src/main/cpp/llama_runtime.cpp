#include "llama_runtime.hpp"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <functional>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "../../../llama.cpp/include/llama-cpp.h"  // IWYU pragma: keep
#include "../../../llama.cpp/common/chat.h"       // IWYU pragma: keep

#include "chat_prompt.hpp"
#include "grammar_sampler.hpp"
#include "prompt_budget.hpp"

namespace kiku {
namespace {

int64_t now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

// Bound one text model to a phone-sized context. The caller may ask for less, never for more.
constexpr int MAX_CONTEXT_TOKENS = 8192;
constexpr int MAX_THREADS = 4;

}  // namespace

struct KikuLlamaSessionImpl {
    llama_model *model = nullptr;
    llama_context *context = nullptr;
    const llama_vocab *vocab = nullptr;
    common_chat_templates_ptr templates;
    bool embeddings = false;
    bool preformatted = false;
    int n_ctx = 0;
    int n_batch = 0;
    std::unordered_map<std::string, llama_adapter_lora *> loras;

    // One generation at a time. session_destroy waits on this after setting cancel, so the model is
    // never freed under a decode in another thread.
    std::mutex mutex;
    std::atomic<bool> cancel_requested{false};
    std::atomic<int64_t> deadline_ms{0};
    std::string last_error;
    std::atomic<int32_t> last_status{static_cast<int32_t>(GenerationStatus::ERROR)};
    std::atomic<int32_t> last_token_count{0};
};

static KikuLlamaSessionImpl *impl(KikuLlamaSession *session) {
    return reinterpret_cast<KikuLlamaSessionImpl *>(session);
}

static bool abort_callback(void *data) {
    auto *self = static_cast<KikuLlamaSessionImpl *>(data);
    if (self->cancel_requested.load(std::memory_order_relaxed)) return true;
    const int64_t deadline = self->deadline_ms.load(std::memory_order_relaxed);
    return deadline > 0 && now_ms() > deadline;
}

static bool load_backends_once() {
    static std::once_flag once;
    static bool loaded = false;
    std::call_once(once, [] {
        llama_backend_init();
        loaded = true;
    });
    return loaded;
}

KikuLlamaSession *session_create(const std::string &model_path,
                                 int n_ctx,
                                 int n_threads,
                                 bool embeddings,
                                 std::string &error,
                                 const SpecialistLoad *specialist) {
    if (!load_backends_once()) {
        error = "backend_init_failed";
        return nullptr;
    }

    auto *session = new (std::nothrow) KikuLlamaSessionImpl();
    if (!session) {
        error = "session_allocation_failed";
        return nullptr;
    }
    session->embeddings = embeddings;
    session->preformatted = specialist != nullptr;

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    // The specialist host runs use mapped CPU weights without a second repacked copy.
    model_params.use_extra_bufts = !specialist;
    if (specialist) {
        model_params.progress_callback = specialist->progress;
        model_params.progress_callback_user_data = specialist->data;
    }
    session->model = llama_model_load_from_file(model_path.c_str(), model_params);
    if (!session->model) {
        error = "model_load_failed";
        delete session;
        return nullptr;
    }
    session->vocab = llama_model_get_vocab(session->model);

    if (!embeddings && !specialist) {
        const char *tmpl = llama_model_chat_template(session->model, nullptr);
        if (!tmpl || !*tmpl) {
            error = "chat_template_missing";
            llama_model_free(session->model);
            delete session;
            return nullptr;
        }
        try {
            session->templates = common_chat_templates_init(session->model, "");
        } catch (const std::exception &) {
            error = "chat_template_unparseable";
            llama_model_free(session->model);
            delete session;
            return nullptr;
        }
    }

    session->n_ctx = std::clamp(n_ctx, 64, MAX_CONTEXT_TOKENS);
    session->n_batch = session->n_ctx;
    const int threads = std::clamp(n_threads, 1, MAX_THREADS);

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(session->n_ctx);
    ctx_params.n_batch = static_cast<uint32_t>(session->n_batch);
    ctx_params.n_ubatch = static_cast<uint32_t>(std::min(session->n_ctx, 512));
    ctx_params.n_threads = threads;
    ctx_params.n_threads_batch = threads;
    ctx_params.embeddings = embeddings;
    ctx_params.pooling_type = embeddings ? LLAMA_POOLING_TYPE_UNSPECIFIED : LLAMA_POOLING_TYPE_NONE;
    ctx_params.abort_callback = abort_callback;
    ctx_params.abort_callback_data = session;
    session->context = llama_init_from_model(session->model, ctx_params);
    if (!session->context) {
        error = "context_init_failed";
        llama_model_free(session->model);
        delete session;
        return nullptr;
    }
    llama_set_abort_callback(session->context, abort_callback, session);
    return reinterpret_cast<KikuLlamaSession *>(session);
}


bool session_set_lora(KikuLlamaSession *session, const std::string &path, float scale, std::string &error) {
    if (!session) {
        error = "session_missing";
        return false;
    }
    auto *self = impl(session);
    std::lock_guard<std::mutex> lock(self->mutex);
    auto found = self->loras.find(path);
    llama_adapter_lora *adapter = nullptr;
    if (found != self->loras.end()) {
        adapter = found->second;
    } else {
        adapter = llama_adapter_lora_init(self->model, path.c_str());
        if (!adapter) {
            error = "lora_load_failed";
            return false;
        }
        self->loras.emplace(path, adapter);
    }
    llama_adapter_lora *adapters[1] = {adapter};
    float scales[1] = {scale};
    if (llama_set_adapters_lora(self->context, adapters, 1, scales) != 0) {
        error = "lora_apply_failed";
        return false;
    }
    return true;
}

void session_destroy(KikuLlamaSession *session) {
    if (!session) return;
    auto *self = impl(session);
    self->cancel_requested.store(true, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lock(self->mutex);
        if (self->context) {
            llama_free(self->context);
            self->context = nullptr;
        }
        for (auto &entry : self->loras) llama_adapter_lora_free(entry.second);
        self->loras.clear();
        if (self->model) {
            llama_model_free(self->model);
            self->model = nullptr;
        }
        self->templates.reset();
        self->vocab = nullptr;
    }
    delete self;
}

void session_cancel(KikuLlamaSession *session) {
    if (!session) return;
    impl(session)->cancel_requested.store(true, std::memory_order_relaxed);
}

static bool build_sampler(llama_sampler *&chain, const llama_vocab *vocab, bool greedy) {
    auto params = llama_sampler_chain_default_params();
    chain = llama_sampler_chain_init(params);
    if (!chain) return false;
    if (greedy) {
        // A restraint model must return the same text for the same input: no penalties (a speaker's real
        // repetition must survive) and no distribution to sample from.
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
        return true;
    }
    llama_sampler_chain_add(chain, llama_sampler_init_penalties(
                                       llama_vocab_n_tokens(vocab), 64, 1.1f, 0.0f, 0.0f));
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(chain, llama_sampler_init_top_p(0.9f, 1));
    // Low temperature keeps a note stable while avoiding a greedy loop; the grammar is the hard constraint.
    llama_sampler_chain_add(chain, llama_sampler_init_temp(0.3f));
    llama_sampler_chain_add(chain, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    return true;
}

GenerationStatus session_generate(KikuLlamaSession *session,
                                  const std::string &system_prompt,
                                  const std::string &user_prompt,
                                  const std::string &grammar,
                                  int max_tokens,
                                  int64_t deadline_ms,
                                  bool greedy,
                                  std::string &output,
                                  int32_t &token_count,
                                  const std::function<bool(const char *, int)> &on_piece) {
    auto *self = impl(session);
    if (!self || self->embeddings || !self->context || !self->model || !self->vocab) {
        return GenerationStatus::ERROR;
    }

    std::lock_guard<std::mutex> lock(self->mutex);
    self->last_error.clear();
    output.clear();
    token_count = 0;
    self->last_status.store(static_cast<int32_t>(GenerationStatus::ERROR), std::memory_order_relaxed);
    self->last_token_count.store(0, std::memory_order_relaxed);
    // Specialist cancellation ends the whole pass; never erase an abort racing entry into JNI.
    if (!self->preformatted) self->cancel_requested.store(false, std::memory_order_relaxed);
    self->deadline_ms.store(deadline_ms > 0 ? now_ms() + deadline_ms : 0, std::memory_order_relaxed);

    if (max_tokens <= 0 || max_tokens > self->n_ctx - 16) {
        self->last_error = "max_tokens_out_of_range";
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::ERROR;
    }

    // Two calls never share a token. Clearing data leaves no KV values behind for the next gate or chunk.
    auto *memory = llama_get_memory(self->context);
    if (memory) llama_memory_clear(memory, true);

    std::string formatted;
    try {
        formatted = self->preformatted ? user_prompt :
            format_chat_prompt(self->templates.get(), system_prompt, user_prompt);
    } catch (const std::exception &) {
        self->last_error = "chat_template_failed";
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::ERROR;
    }
    if (formatted.empty()) {
        self->last_error = "chat_template_empty";
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::ERROR;
    }

    // Specialist prompts include any required BOS explicitly. Parse their delimiters, but do not
    // prepend a second BOS to Gemma or add anything to the raw Spokenly/Qwen prompt.
    const bool add_special = !self->preformatted;
    int32_t n_tokens = llama_tokenize(self->vocab, formatted.data(), static_cast<int32_t>(formatted.size()),
                                      nullptr, 0, add_special, true);
    if (n_tokens < 0) n_tokens = -n_tokens;
    if (n_tokens <= 0) {
        self->last_error = "tokenize_failed";
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::ERROR;
    }

    std::vector<llama_token> prompt_tokens(static_cast<size_t>(n_tokens));
    const int32_t written = llama_tokenize(self->vocab, formatted.data(),
                                           static_cast<int32_t>(formatted.size()), prompt_tokens.data(),
                                           n_tokens, add_special, true);
    if (written < 0) {
        self->last_error = "tokenize_failed";
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::ERROR;
    }
    prompt_tokens.resize(static_cast<size_t>(written));

    if (!prompt_fits(static_cast<int>(prompt_tokens.size()), self->n_batch, self->n_ctx, max_tokens)) {
        self->last_error = "prompt_overflow";
        self->last_status.store(static_cast<int32_t>(GenerationStatus::PROMPT_OVERFLOW), std::memory_order_relaxed);
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::PROMPT_OVERFLOW;
    }

    llama_sampler *chain = nullptr;
    if (!build_sampler(chain, self->vocab, greedy)) {
        self->last_error = "sampler_init_failed";
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::ERROR;
    }
    GrammarSampler grammar_sampler;
    if (!grammar_sampler.rebuild(self->vocab, grammar)) {
        llama_sampler_free(chain);
        self->last_error = "grammar_invalid";
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return GenerationStatus::ERROR;
    }

    auto fail = [&](const char *reason, GenerationStatus status) {
        llama_sampler_free(chain);
        grammar_sampler.reset();
        self->last_error = reason;
        self->last_status.store(static_cast<int32_t>(status), std::memory_order_relaxed);
        self->last_token_count.store(token_count, std::memory_order_relaxed);
        self->deadline_ms.store(0, std::memory_order_relaxed);
        return status;
    };

    llama_batch batch = llama_batch_get_one(prompt_tokens.data(), static_cast<int32_t>(prompt_tokens.size()));
    if (llama_decode(self->context, batch) != 0) {
        const bool cancelled = self->cancel_requested.load(std::memory_order_relaxed);
        const bool past_deadline = self->deadline_ms.load(std::memory_order_relaxed) > 0 &&
                                   now_ms() > self->deadline_ms.load(std::memory_order_relaxed);
        if (cancelled) return fail("cancelled", GenerationStatus::CANCELLED);
        if (past_deadline) return fail("deadline", GenerationStatus::DEADLINE);
        return fail("prompt_decode_failed", GenerationStatus::ERROR);
    }

    const int n_vocab = llama_vocab_n_tokens(self->vocab);
    std::vector<llama_token_data> candidates;
    GenerationStatus status = GenerationStatus::MAX_TOKENS;

    while (token_count < max_tokens) {
        if (self->cancel_requested.load(std::memory_order_relaxed)) {
            status = GenerationStatus::CANCELLED;
            break;
        }
        const int64_t deadline = self->deadline_ms.load(std::memory_order_relaxed);
        if (deadline > 0 && now_ms() > deadline) {
            status = GenerationStatus::DEADLINE;
            break;
        }

        const llama_token token = grammar_sampler.sample(self->context, chain, candidates, n_vocab);
        if (grammar_sampler.active() && token < 0) {
            return fail("grammar_sample_failed", GenerationStatus::ERROR);
        }
        if (llama_vocab_is_eog(self->vocab, token)) {
            status = GenerationStatus::ENDED;
            break;
        }

        char piece[256];
        const int n_piece = llama_token_to_piece(self->vocab, token, piece, sizeof(piece), 0, false);
        if (self->preformatted && n_piece <= 0) {
            return fail("invalid_token_piece", GenerationStatus::ERROR);
        }
        if (n_piece > 0) {
            output.append(piece, static_cast<size_t>(n_piece));
            token_count++;
            if (on_piece && !on_piece(piece, n_piece)) {
                return fail("partial_listener_failed", GenerationStatus::ERROR);
            }
        }

        llama_token next = token;
        batch = llama_batch_get_one(&next, 1);
        if (llama_decode(self->context, batch) != 0) {
            const bool cancelled = self->cancel_requested.load(std::memory_order_relaxed);
            const int64_t deadline = self->deadline_ms.load(std::memory_order_relaxed);
            if (cancelled) {
                status = GenerationStatus::CANCELLED;
            } else if (deadline > 0 && now_ms() > deadline) {
                status = GenerationStatus::DEADLINE;
            } else {
                return fail("token_decode_failed", GenerationStatus::ERROR);
            }
            break;
        }
    }

    llama_sampler_free(chain);
    grammar_sampler.reset();
    self->last_status.store(static_cast<int32_t>(status), std::memory_order_relaxed);
    self->last_token_count.store(token_count, std::memory_order_relaxed);
    self->deadline_ms.store(0, std::memory_order_relaxed);
    // The next call clears too, but clearing here means an idle session holds no context from the last one.
    if (memory) llama_memory_clear(memory, true);
    return status;
}

int32_t session_last_status(KikuLlamaSession *session) {
    return session ? impl(session)->last_status.load(std::memory_order_relaxed) : -1;
}

int32_t session_last_token_count(KikuLlamaSession *session) {
    return session ? impl(session)->last_token_count.load(std::memory_order_relaxed) : 0;
}

int32_t session_context_tokens(KikuLlamaSession *session) {
    auto *self = impl(session);
    if (!self || !self->context) return 0;
    auto *memory = llama_get_memory(self->context);
    if (!memory) return 0;
    const llama_pos max_pos = llama_memory_seq_pos_max(memory, 0);
    return max_pos < 0 ? 0 : max_pos + 1;
}

bool session_embed(KikuLlamaSession *session,
                   const std::string &text,
                   std::vector<float> &embedding,
                   std::string &error) {
    auto *self = impl(session);
    if (!self || !self->embeddings || !self->context || !self->vocab) {
        error = "not_embedding_session";
        return false;
    }

    std::lock_guard<std::mutex> lock(self->mutex);
    self->last_error.clear();
    auto *memory = llama_get_memory(self->context);
    if (memory) llama_memory_clear(memory, true);

    int32_t n_tokens = llama_tokenize(self->vocab, text.data(), static_cast<int32_t>(text.size()),
                                      nullptr, 0, true, true);
    if (n_tokens < 0) n_tokens = -n_tokens;
    // Noncausal encode asserts that the entire input fits in one physical batch.
    // Return a recoverable error before llama_decode; the document adapter can split it.
    if (n_tokens <= 0 || n_tokens > self->n_ctx - 2 ||
        static_cast<uint32_t>(n_tokens) > llama_n_ubatch(self->context)) {
        error = "embedding_input_out_of_range";
        self->last_error = error;
        return false;
    }
    std::vector<llama_token> tokens(static_cast<size_t>(n_tokens));
    const int32_t written = llama_tokenize(self->vocab, text.data(), static_cast<int32_t>(text.size()),
                                           tokens.data(), n_tokens, true, true);
    if (written < 0) {
        error = "tokenize_failed";
        self->last_error = error;
        return false;
    }
    tokens.resize(static_cast<size_t>(written));

    llama_batch batch = llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()));
    if (llama_decode(self->context, batch) != 0) {
        error = "embedding_decode_failed";
        self->last_error = error;
        return false;
    }

    const float *raw = llama_get_embeddings_seq(self->context, 0);
    if (!raw) {
        error = "embedding_missing";
        self->last_error = error;
        return false;
    }
    const int32_t n_embd = llama_model_n_embd_out(self->model);
    if (n_embd <= 0) {
        error = "embedding_dimension_missing";
        self->last_error = error;
        return false;
    }
    embedding.assign(raw, raw + n_embd);
    if (memory) llama_memory_clear(memory, true);
    return true;
}

const std::string &session_last_error(KikuLlamaSession *session) {
    static const std::string empty;
    if (!session) return empty;
    return impl(session)->last_error;
}

}  // namespace kiku
