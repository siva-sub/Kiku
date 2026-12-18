package com.kiku.app.controller

/** A content-free failure description: the exception's message or its class, never transcript text. */
internal fun Throwable.describe(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
