#include "chat_prompt.hpp"

#include <exception>
#include "../../../llama.cpp/include/llama-cpp.h"  // IWYU pragma: keep
#include "../../../llama.cpp/common/chat.h"

std::string format_chat_prompt(const common_chat_templates *templates,
                               const std::string &system_prompt,
                               const std::string &user_prompt) {
    if (!templates) return {};

    common_chat_templates_inputs inputs;
    if (!system_prompt.empty()) {
        common_chat_msg system;
        system.role = "system";
        system.content = system_prompt;
        inputs.messages.push_back(system);
    }

    common_chat_msg user;
    user.role = "user";
    user.content = user_prompt;
    inputs.messages.push_back(user);

    // The assistant cue is what tells the model to answer instead of continuing the user's turn.
    inputs.add_generation_prompt = true;
    // Qwen3.5 thinks unless told not to; its template then emits an empty  thinking block and the reply
    // starts immediately. Also covers other templates that read the flag.
    inputs.enable_thinking = false;
    // Render the template only. Kiku decodes its own token stream and parses under a GBNF grammar.
    inputs.force_pure_content = true;

    try {
        return common_chat_templates_apply(templates, inputs).prompt.str();
    } catch (const std::exception &) {
        return {};
    }
}
