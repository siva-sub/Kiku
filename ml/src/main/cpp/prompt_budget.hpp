#pragma once

// The two ceilings a prompt must clear before it is decoded: the logical batch and the context left over
// after reserving the output. The eight-token reserve is BOS/EOS and template punctuation; refusing an
// oversized prompt is the only honest alternative to silently truncating the instructions.
inline bool prompt_fits(int tokens, int batch, int context, int output) {
    return tokens > 0 && output > 0 && tokens <= batch && tokens <= context - output - 8;
}
