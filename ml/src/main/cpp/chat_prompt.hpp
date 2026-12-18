#pragma once

#include <string>

struct common_chat_templates;

// Render one user turn through the GGUF's own Jinja template, with the assistant generation cue and
// thinking disabled. Qwen3.5's template spends the token budget in a  thinking block unless
// enable_thinking is false, which is why this is set here rather than left to llama.cpp's default.
//
// Returns an empty string when [templates] is null or the template throws: a Kiku note is never
// generated from a guessed turn format. The caller refuses the request instead.
std::string format_chat_prompt(const common_chat_templates *templates,
                               const std::string &system_prompt,
                               const std::string &user_prompt);
