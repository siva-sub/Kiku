#pragma once

#include <string>
#include <vector>
#include "../../../llama.cpp/include/llama.h"

// A GBNF grammar applied at sample time. It is held outside the ordinary sampler chain because a grammar
// sampler placed after top_k writes -INFINITY without clearing the sorted flag; with a one-token probe plus
// upstream's rejection shape, an invalid first draw is retried with the grammar applied before the chain.
class GrammarSampler {
public:
    ~GrammarSampler() { reset(); }

    // An empty grammar means "unconstrained". A grammar that fails to parse returns false so the caller
    // refuses the generation instead of sampling unconstrained.
    bool rebuild(const llama_vocab *vocab, const std::string &grammar);

    void reset();

    bool active() const { return grammar_ != nullptr; }

    // Sample one token from [chain], constrained by the grammar when one is active.
    llama_token sample(llama_context *context,
                       llama_sampler *chain,
                       std::vector<llama_token_data> &candidates,
                       int n_vocab);

private:
    llama_sampler *grammar_ = nullptr;
};
