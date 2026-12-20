#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

// One loaded GGUF and its context. Generation and embedding modes are separate because a pooled
// embedding context does not produce logits, and a generation context must not pool.
struct KikuLlamaSession;

namespace kiku {

enum class GenerationStatus : int32_t {
    OK = 0,
    ENDED = 1,
    MAX_TOKENS = 2,
    DEADLINE = 3,
    CANCELLED = 4,
    PROMPT_OVERFLOW = 5,
    ERROR = 6
};

// Present only for preformatted specialist passes. The loader polls on the calling thread before
// each tensor, while the caller cannot yet signal session_cancel with a session handle.
struct SpecialistLoad {
    bool (*progress)(float, void *);
    void *data;
};

// Loaded once per process. Returns null with [error] set; never aborts the caller.
KikuLlamaSession *session_create(const std::string &model_path,
                                 int n_ctx,
                                 int n_threads,
                                 bool embeddings,
                                 std::string &error,
                                 const SpecialistLoad *specialist = nullptr);

// Apply a llama.cpp LoRA adapter from a local GGUF. The adapter is cached for this session; a later call with a
// different path replaces the active adapter set. Returns false with [error] on an unreadable/incompatible adapter.
bool session_set_lora(KikuLlamaSession *session, const std::string &path, float scale, std::string &error);

// Blocks until an in-flight generate has observed cancellation, then frees the context and model.
void session_destroy(KikuLlamaSession *session);

// One call, one context. Clears the KV cache before and after the call, so two gate calls or two note
// chunks never see each other's tokens. Returns the status and appends raw token bytes to [output].
GenerationStatus session_generate(KikuLlamaSession *session,
                                  const std::string &system_prompt,
                                  const std::string &user_prompt,
                                  const std::string &grammar,
                                  int max_tokens,
                                  int64_t deadline_ms,
                                  bool greedy,
                                  std::string &output,
                                  int32_t &token_count,
                                  const std::function<bool(const char *, int)> &on_piece);

void session_cancel(KikuLlamaSession *session);

// Position after the last decode, or 0 after a clear. Used by the context-isolation test.
int32_t session_context_tokens(KikuLlamaSession *session);

// Last completed call's status and emitted token count. Read after session_generate returns.
int32_t session_last_status(KikuLlamaSession *session);
int32_t session_last_token_count(KikuLlamaSession *session);

// EmbeddingGemma: mean pool over the sequence, copied raw. Kotlin normalises and checks the dimension.
bool session_embed(KikuLlamaSession *session,
                   const std::string &text,
                   std::vector<float> &embedding,
                   std::string &error);

const std::string &session_last_error(KikuLlamaSession *session);

}  // namespace kiku
