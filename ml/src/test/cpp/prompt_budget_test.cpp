#include <cassert>
#include "../../main/cpp/prompt_budget.hpp"

int main() {
    assert(prompt_fits(512, 1024, 4096, 512));
    assert(!prompt_fits(1025, 1024, 4096, 512));
    assert(!prompt_fits(4000, 4096, 4096, 512));
    assert(!prompt_fits(1, 4096, 128, 512));
    assert(!prompt_fits(0, 4096, 4096, 512));
    assert(!prompt_fits(100, 4096, 4096, 0));

    // The real generator's default: 4096 context, 1024 reserved output, 8 special tokens. The
    // integrated notes request asks for 700 output tokens, so a 512 cap would refuse it.
    assert(prompt_fits(3064, 4096, 4096, 1024));
    assert(!prompt_fits(3065, 4096, 4096, 1024));
    assert(prompt_fits(3064, 4096, 4096, 700));
}
