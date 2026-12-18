package com.kiku.app.controller

import org.junit.Assert.assertEquals
import org.junit.Test

class JsonTextTest {

    @Test
    fun `escapes quotes newlines and control characters`() {
        assertEquals("\"a\\\"b\\nc\\u0001\"", JsonText.string("a\"b\nc\u0001"))
    }

    @Test
    fun `builds a bounded object and array`() {
        val objectJson = JsonText.obj(
            listOf(
                "name" to JsonText.string("Ana"),
                "count" to JsonText.number(2L),
                "ok" to JsonText.bool(true),
                "due" to JsonText.nullable(null)
            )
        )
        val arrayJson = JsonText.array(listOf(objectJson))

        assertEquals("""{"name":"Ana","count":2,"ok":true,"due":null}""", objectJson)
        assertEquals("[$objectJson]", arrayJson)
    }
}
