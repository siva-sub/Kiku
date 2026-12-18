#include <cassert>
#include <fstream>
#include <sstream>
#include <string>

#include "../../main/cpp/chat_prompt.hpp"
#include "chat.h"

// CMake supplies the absolute fixture directory. The fallback only lets a syntax-only host analysis
// parse this file; it is never used by the built test.
#ifndef TEMPLATE_DIR
#define TEMPLATE_DIR "../../ml/src/test/cpp/templates"
#endif

static std::string read_template() {
    std::ifstream in(std::string(TEMPLATE_DIR) + "/qwen3.5.jinja");
    assert(in);
    std::stringstream stream;
    stream << in.rdbuf();
    return stream.str();
}

int main() {
    const std::string user = "Summarise this meeting in one sentence.";

    // Qwen3.5 thinks unless enable_thinking is false. With it off the template closes an empty thinking
    // block and the assistant turn starts immediately; that suffix is the observable contract.
    // The tag names are spliced so this source file itself does not contain a literal HTML-looking tag.
    const std::string think_open = "<" + std::string("think") + ">";
    const std::string think_close = "<" + std::string("/think") + ">";
    const std::string thinking_off =
        "<|im_start|>assistant\n" + think_open + "\n\n" + think_close + "\n\n";

    auto templates = common_chat_templates_init(nullptr, read_template(), "", "<|im_end|>");
    const std::string prompt = format_chat_prompt(templates.get(), "", user);
    assert(!prompt.empty());
    assert(prompt.size() > thinking_off.size());
    assert(prompt.compare(prompt.size() - thinking_off.size(), thinking_off.size(), thinking_off) == 0);
    assert(prompt.find("<|im_start|>system") == std::string::npos);
    assert(prompt.find(user) != std::string::npos);

    // A system turn is rendered before the user turn, and still disables thinking.
    const std::string system = "You write action items only.";
    const std::string with_system = format_chat_prompt(templates.get(), system, user);
    assert(with_system.find("<|im_start|>system\n" + system) != std::string::npos);
    assert(with_system.find(thinking_off) != std::string::npos);

    // No template is an empty prompt, never a guessed turn format; the generator refuses it.
    assert(format_chat_prompt(nullptr, "", user).empty());
    assert(format_chat_prompt(nullptr, system, user).empty());

    // A template that throws at render time is also empty, for the same reason.
    auto broken = common_chat_templates_init(nullptr, "{{ raise_exception('unsupported') }}", "", "");
    if (broken) {
        assert(format_chat_prompt(broken.get(), "", user).empty());
    }
}
