#include "grammar_sampler.hpp"

#include <cmath>
#include <cstdio>

// stderr reaches logcat on Android and a terminal in the host native test; one macro keeps both builds
// free of the NDK-only log header.
#define LOGE(...) (fprintf(stderr, __VA_ARGS__), fprintf(stderr, "\n"))

namespace {

void load_logits(llama_context *context, std::vector<llama_token_data> &candidates, int n_vocab) {
    const float *logits = llama_get_logits_ith(context, -1);
    candidates.resize(static_cast<size_t>(n_vocab));
    for (llama_token token = 0; token < n_vocab; token++) {
        candidates[static_cast<size_t>(token)] = {token, logits[token], 0.0f};
    }
}

}  // namespace

void GrammarSampler::reset() {
    if (grammar_) {
        llama_sampler_free(grammar_);
        grammar_ = nullptr;
    }
}

bool GrammarSampler::rebuild(const llama_vocab *vocab, const std::string &grammar) {
    reset();
    if (grammar.empty()) return true;

    llama_sampler *parsed = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
    if (!parsed) {
        LOGE("Grammar failed to parse; refusing to generate unconstrained");
        return false;
    }
    grammar_ = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (!grammar_) {
        llama_sampler_free(parsed);
        LOGE("Failed to create grammar chain");
        return false;
    }
    llama_sampler_chain_add(grammar_, parsed);
    return true;
}

llama_token GrammarSampler::sample(llama_context *context,
                                   llama_sampler *chain,
                                   std::vector<llama_token_data> &candidates,
                                   int n_vocab) {
    if (!grammar_) {
        return llama_sampler_sample(chain, context, -1);
    }

    load_logits(context, candidates, n_vocab);
    llama_token_data_array candidate_array = {candidates.data(), candidates.size(), -1, false};
    llama_sampler_apply(chain, &candidate_array);
    llama_token selected = candidate_array.data[candidate_array.selected].id;

    // Probe the grammar through a one-element array so an invalid draw does not consume grammar state.
    llama_token_data probe = {selected, 1.0f, 0.0f};
    llama_token_data_array probe_array = {&probe, 1, -1, false};
    llama_sampler_apply(grammar_, &probe_array);
    if (probe_array.data[0].logit == -INFINITY) {
        load_logits(context, candidates, n_vocab);
        candidate_array = {candidates.data(), candidates.size(), -1, false};
        // Grammar first, chain second: the order that leaves the sorted flag honest.
        llama_sampler_apply(grammar_, &candidate_array);
        llama_sampler_apply(chain, &candidate_array);
        selected = candidate_array.data[candidate_array.selected].id;
    }

    llama_sampler_accept(grammar_, selected);
    llama_sampler_accept(chain, selected);
    return selected;
}
