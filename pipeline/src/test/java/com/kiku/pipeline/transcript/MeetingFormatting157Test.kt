package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeetingFormatting157Test {
    @Test
    fun `formats the complete input without removing fillers repetition or layout`() {
        val raw = "  um we we we met Zhoan  "
        assertEquals("  Um we we we met Zhoan.  ", MeetingFormatting157.format(raw))
        assertEquals("Um we asked? Then we agreed.", MeetingFormatting157.format("um we asked? then we agreed"))
        assertEquals("We asked Dr. lane.", MeetingFormatting157.format("we asked Dr. lane"))
        assertEquals("We asked?", MeetingFormatting157.format("we asked?"))
        assertEquals("We agreed,", MeetingFormatting157.format("we agreed,"))
        assertEquals("   ", MeetingFormatting157.format("   "))
    }

    @Test
    fun `allows only sentence-leading ASCII case and punctuation at proven boundaries`() {
        val raw = "um we agreed then we shipped  "
        val safe = "Um we agreed, then we shipped.  "
        assertEquals(safe, MeetingFormatting157.accept(raw, safe))
        assertEquals(raw, MeetingFormatting157.accept(raw, raw))
        rejects(
            raw,
            "UM we agreed then we shipped.  ",
            "Um we Agreed then we shipped.  ",
            "Um we agreed then we shipped?  ",
            "Um we agreed! then we shipped.  ",
            "Um we agreed. then we shipped.  ",
            "Um we agreed,, then we shipped.  ",
            "Um we agreed ,then we shipped.  ",
            "Um we agreed then we shipped  ."
        )
        rejects("we agreed?", "We agreed.", "We agreed", "We agreed?.")
        rejects("we agreed, then left", "We agreed; then left.", "We agreed then left.")
        rejects("", "A newly invented meeting.")
    }

    @Test
    fun `protects unknown names and same-script language switches`() {
        val raw = "we met Zhoan then saya setuju"
        assertEquals("We met Zhoan, then saya setuju.", MeetingFormatting157.accept(raw, "We met Zhoan, then saya setuju."))
        rejects(
            raw,
            "We met Joan then saya setuju.",
            "We met Zhoan then I agree.",
            "We met Zhoan then Saya setuju.",
            "We met Zhoan then setuju saya.",
            "We met Zhoan thensaya setuju.",
            "We met Zhoan then sa ya setuju.",
            "We met Zhoan then sa,ya setuju."
        )
    }

    @Test
    fun `preserves mixed scripts combining marks and individual Unicode code points`() {
        val raw = "we meet தமிழ் tomorrow"
        assertEquals("We meet தமிழ் tomorrow.", MeetingFormatting157.format(raw))
        rejects(raw, "We meet தமிழ tomorrow.", "We meet Tamil tomorrow.", "We meet தமிழ் tomorrоw.")
        rejects("e\u0301lan", "E\u0301lan", "Élan", "élan")
        rejects("weiß", "Weiß", "WEISS", "weiss")
        rejects("istanbul", "İstanbul", "ıstanbul")
        rejects("xதமிழ்", "Xதமிழ்", "x,தமிழ்")
        assertEquals("𠮷野。", MeetingFormatting157.format("𠮷野"))
        assertEquals("我们开会。", MeetingFormatting157.accept("我们开会", "我们开会。"))
        assertEquals("我们开会， 然后回家。", MeetingFormatting157.accept("我们开会 然后回家", "我们开会， 然后回家。"))
        rejects("我们开会", "我们开会.", "我们，开会。", "我們開會。")
    }

    @Test
    fun `leaves contractions hyphenated words and symbol-bearing atoms alone`() {
        val raw = "don't use state-of-the-art C++"
        assertEquals(raw, MeetingFormatting157.format(raw))
        rejects(
            raw,
            "Don't use state-of-the-art C++",
            "dont use state-of-the-art C++",
            "don’t use state-of-the-art C++",
            "don't use state of the art C++",
            "don't use state‐of-the-art C++",
            "don't use state-of-the-art C+",
            "don't use state-of-the-art C++."
        )
    }

    @Test
    fun `copies recognized opaque spans exactly regardless of case or punctuation`() {
        val raw = "use ‘leave 'it' here’ R2-D2 and 25,000 with sam@example.com before https://example.com/Ab"
        assertEquals("Use" + raw.drop(3), MeetingFormatting157.format(raw))
        rejects(
            raw,
            raw.replace("leave", "Leave"),
            raw.replace("here’", "here.’"),
            raw.replace("R2-D2", "r2-D2"),
            raw.replace("25,000", "25.000"),
            raw.replace("sam@", "Sam@"),
            raw.replace("/Ab", "/ab"),
            "$raw."
        )
        rejects("use 12 widgets", "Use 12, widgets.", "Use 1,2 widgets.")
        rejects("email sam@example.com", "Email sam@example.com.")
        rejects("she said “yes”", "She said “yes.”", "She said “yes”.")
        assertEquals("She said “yes” twice.", MeetingFormatting157.format("she said “yes” twice"))
        assertEquals("She said “yes   ", MeetingFormatting157.format("she said “yes   "))
    }

    @Test
    fun `does not punctuate payloads or uncertain tails`() {
        for (tail in listOf(
            "25,000", "archive.tar.gz", "v2", "C#", "[done]", "https://example.com/foo", "...", "---", "│",
            "emoji🙂", "✅", "👍🏽", "👩‍💻", "han\uFE0F", "a\uD800", "a\uDC00", "இல்லை", "汉\uFE00"
        )) {
            val raw = "use $tail"
            assertEquals(raw, "Use $tail", MeetingFormatting157.format(raw))
            rejects(raw, "Use $tail.", "Use $tail。")
        }
        assertEquals("---", MeetingFormatting157.format("---"))
        assertEquals("We agreed\n---", MeetingFormatting157.format("we agreed\n---"))
    }

    @Test
    fun `keeps NBSP controls and emoji exact without treating them as space`() {
        val raw = "we meet\u00A0tomorrow"
        assertEquals("We meet\u00A0tomorrow", MeetingFormatting157.format(raw))
        rejects(raw, "We meet tomorrow.", "We meet,\u00A0tomorrow", "We meet\u00A0tomorrow.")
        val controls = "we meet\u200D tomorrow\u0001\r\n"
        assertEquals("We meet\u200D tomorrow\u0001\r\n", MeetingFormatting157.format(controls))
        rejects(controls, "We meet tomorrow\u0001\r\n", "We meet\u200D tomorrow.\u0001\r\n")
        rejects("we saw 🙂 today", "We saw 🙃 today.", "We saw 🙂\uFE0F today.")
    }

    @Test
    fun `deterministic formatting is idempotent and admissible against its raw input`() {
        for (raw in listOf("we met Zhoan", "我们开会", "we agreed? then we shipped", "  he said \"um   ", "")) {
            val formatted = MeetingFormatting157.format(raw)
            assertEquals(formatted, MeetingFormatting157.format(formatted))
            assertEquals(formatted, MeetingFormatting157.accept(raw, formatted))
        }
    }

    @Test
    fun `formats fragments without adding stops or dropping decoder marks`() {
        for ((raw, expected) in listOf(
            "  we agreed  " to "  We agreed  ",
            "we asked? then we agreed" to "We asked? Then we agreed",
            "we agreed.  " to "We agreed.  ",
            "we agreed!" to "We agreed!",
            "we agreed," to "We agreed,",
            "𠮷野" to "𠮷野",
            "我们开会。  " to "我们开会。  ",
            "我们开会！" to "我们开会！",
            "நாம் நாளை சந்திப்போம்" to "நாம் நாளை சந்திப்போம்",
            "நாம் சந்திப்போம்!" to "நாம் சந்திப்போம்!",
            "we meet தமிழ் tomorrow" to "We meet தமிழ் tomorrow",
            "we meet தமிழ் 明天" to "We meet தமிழ் 明天"
        )) {
            val formatted = MeetingFormatting157.formatFragment(raw)
            assertEquals(raw, expected, formatted)
            assertEquals(formatted, MeetingFormatting157.formatFragment(formatted))
            assertEquals(formatted, MeetingFormatting157.acceptFragment(raw, formatted))
        }
    }

    @Test
    fun `fragment proposal gate allows internal commas but not new terminal marks`() {
        val english = "we agreed then left  "
        val han = "我们开会 然后回家"
        val mixed = "we meet தமிழ் tomorrow"
        val withComma = "We agreed, then left  "
        val hanWithComma = "我们开会， 然后回家"

        assertEquals(withComma, MeetingFormatting157.acceptFragment(english, withComma))
        assertEquals(hanWithComma, MeetingFormatting157.acceptFragment(han, hanWithComma))
        assertNull(MeetingFormatting157.acceptFragment(english, "We agreed, then left.  "))
        assertNull(MeetingFormatting157.acceptFragment(han, "$hanWithComma。"))
        assertNull(MeetingFormatting157.acceptFragment(mixed, "We meet தமிழ் tomorrow."))
        assertNull(MeetingFormatting157.acceptFragment(mixed, "We meet, தமிழ் tomorrow"))
        assertNull(MeetingFormatting157.acceptFragment(mixed, "We meet Tamil tomorrow"))
        assertNull(MeetingFormatting157.acceptFragment("நாம் சந்திப்போம்", "நாம் சந்திப்போம்."))
        assertNull(MeetingFormatting157.acceptFragment("we agreed", "We agreed?"))
        assertNull(MeetingFormatting157.acceptFragment("we agreed?", "We agreed"))
        assertNull(MeetingFormatting157.acceptFragment("we agreed?", "We agreed."))
    }

    @Test
    fun `fragments preserve opaque spans and bypass uncertain edits`() {
        val raw = "use ‘leave it here’ R2-D2 with sam@example.com or https://example.com/Ab."
        val safe = "Use" + raw.drop(3)
        assertEquals(safe, MeetingFormatting157.formatFragment(raw))
        assertEquals(safe, MeetingFormatting157.acceptFragment(raw, safe))
        assertNull(MeetingFormatting157.acceptFragment(raw, safe.replace("here’", "here.’")))
        assertNull(MeetingFormatting157.acceptFragment(raw, safe.replace("R2-D2", "R2-D3")))
        assertNull(MeetingFormatting157.acceptFragment(raw, safe.replace("sam@", "Sam@")))
        assertNull(MeetingFormatting157.acceptFragment(raw, safe.removeSuffix(".")))

        for (untouched in listOf("", "   ", "e\u0301lan", "don't run", "'already clipped.  ", "https://example.com/Ab?")) {
            assertEquals(untouched, MeetingFormatting157.formatFragment(untouched))
            assertEquals(untouched, MeetingFormatting157.acceptFragment(untouched, untouched))
        }
        assertNull(MeetingFormatting157.acceptFragment("e\u0301lan", "E\u0301lan"))
        assertNull(MeetingFormatting157.acceptFragment("we agreed", "We Agreed"))
        assertNull(MeetingFormatting157.acceptFragment("", "."))
    }

    @Test
    fun `complete text keeps its legacy stop insertion unless callers opt in`() {
        for ((raw, fragment, stopped) in listOf(
            Triple("we agreed  ", "We agreed  ", "We agreed.  "),
            Triple("我们开会", "我们开会", "我们开会。")
        )) {
            assertEquals(stopped, MeetingFormatting157.format(raw))
            assertEquals(stopped, MeetingFormatting157.accept(raw, stopped))
            assertEquals(fragment, MeetingFormatting157.formatFragment(raw))
            assertNull(MeetingFormatting157.acceptFragment(raw, stopped))
        }
    }

    private fun rejects(source: String, vararg candidates: String) {
        for (candidate in candidates) {
            assertNull("unexpected candidate: $candidate", MeetingFormatting157.accept(source, candidate))
        }
    }
}
