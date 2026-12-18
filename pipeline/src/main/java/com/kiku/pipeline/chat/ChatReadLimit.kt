package com.kiku.pipeline.chat

/**
 * A bounded journal read. Callers that need older messages can page by increasing the bound; a returned
 * conversation/summary marked truncated is honest about the prefix it actually read.
 */
data class ChatReadLimit(
    val maxBytes: Int = 1_048_576,
    val maxRecords: Int = 20_000
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
        require(maxRecords > 0) { "maxRecords must be positive" }
    }
}

/** Result of the explicit once-at-process-start pending-turn recovery. */
data class ChatRecovery(
    val recoveredConversations: Int,
    val truncatedConversationIds: List<String>
)
