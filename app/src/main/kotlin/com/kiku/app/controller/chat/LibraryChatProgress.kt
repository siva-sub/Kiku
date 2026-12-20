package com.kiku.app.controller.chat

import com.kiku.app.controller.ChatProgress
import com.kiku.pipeline.text.GeneratedText
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/**
 * The local grammar puts the answer after the second tab, followed by a newline and the citation fields.
 * Track only delimiters on the single native decode thread: no text buffer or per-token UI work. The
 * engine still validates the original result, and its timeout can cancel us before native callbacks stop.
 */
internal suspend fun decodeWithProgress(
    onProgress: (ChatProgress) -> Unit,
    decode: suspend ((String) -> Unit) -> GeneratedText
): GeneratedText {
    val context = currentCoroutineContext()
    context.ensureActive()
    var stage = ChatProgress.READING
    var tabs = 0
    onProgress(stage)
    return decode { piece ->
        for (char in piece) {
            if (!context.isActive || stage == ChatProgress.CHECKING) break
            if (char == '\t') {
                tabs++
            } else if (tabs == 2) {
                val next = if (char == '\n') ChatProgress.CHECKING else ChatProgress.WRITING
                if (next != stage) {
                    stage = next
                    onProgress(stage)
                }
            }
        }
    }
}
