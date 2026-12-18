package com.kiku.pipeline.chat

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** One deterministic digest spelling for scope revisions, citations and corpus identity. */
internal object ChatDigest {

    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    fun revision(vararg parts: String): String = sha256(parts.joinToString("\u001F"))
}
