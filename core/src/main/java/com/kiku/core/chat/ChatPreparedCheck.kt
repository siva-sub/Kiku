package com.kiku.core.chat

/**
 * The pre-transmit verdict for a frozen chat request (ADR-0029). The parent may ask for this immediately before
 * consent and again immediately before sending; [Ready] means the conversation is still pending, the exact scope
 * and epoch are current, and every excerpt still resolves to visible, unchanged source text.
 */
sealed interface ChatPreparedCheck {
    data object Ready : ChatPreparedCheck

    data class Rejected(
        val failure: ChatFailure,
        val expectedScopeRevision: String? = null,
        val actualScopeRevision: String? = null,
        val expectedScopeEpoch: Long? = null,
        val actualScopeEpoch: Long? = null
    ) : ChatPreparedCheck
}
