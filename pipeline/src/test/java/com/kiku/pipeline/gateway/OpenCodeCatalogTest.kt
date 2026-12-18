package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeCatalogTest {
    // Trimmed public responses: https://opencode.ai/docs/console/api/models/#inference-model-lists
    @Test
    fun `Go keeps paid and zero-priced text chat models with their declared training and region flags`() {
        val models = OpenCodeCatalog.load(go = true) { go ->
            assertTrue(go)
            """
            {"object":"list","data":[
              {"id":"beam-contributor","object":"model","created":1797569601,"owned_by":"opencode",
               "name":"Beam Contributor","type":"chat","modalities":{"input":["text"],"output":["text"]},
               "limit":{"context":1048576,"output":131072},
               "capabilities":{"reasoning":{"supported":true,"effort":["low","medium","high","xhigh","max"]},
                               "temperature":true},
               "cost":{"text":{"input":{"price":0,"cache":{"read":0}},"output":{"price":0}}},
               "api":{"chat-completions":{"base_url":"$GO_OPENAI","sdk":{"aisdk":"@ai-sdk/openai-compatible"}}},
               "recommended_api":"chat-completions",
               "go":{"monthly_usage":null,"training":true,"zdr":false,"limited_regions":true}},
              {"id":"grok-4.7","object":"model","name":"Grok 4.7","type":"chat",
               "cost":{"text":{"input":{"price":2,"cache":{"read":0.5}},"output":{"price":6}}},
               "api":{"responses":{"base_url":"$GO_OPENAI"}},"recommended_api":"responses",
               "go":{"monthly_usage":{"go":15},"training":false,"zdr":false,"limited_regions":false}}
            ]}
            """
        }
        assertEquals(
            listOf(
                OpenCodeModel(
                    "beam-contributor", "Beam Contributor", GO_OPENAI, true, true, true, true,
                    context = 1_048_576, output = 131_072, reasoning = true,
                    reasoningEfforts = listOf("low", "medium", "high", "xhigh", "max"), temperature = true
                ),
                OpenCodeModel("grok-4.7", "Grok 4.7", "$GO_OPENAI/responses", true, false, false, false)
            ),
            models
        )
    }

    @Test
    fun `standard requires numeric zero for both text prices regardless of id or name`() {
        val entries = listOf(
            """{"id":"big-pickle","name":"Big Pickle","object":"model","owned_by":"opencode","type":"chat",
                "limit":{"context":200000,"input":160000,"output":32000},
                "capabilities":{"reasoning":{"supported":true},"temperature":true},
                "cost":{"text":{"input":{"price":0,"cache":{"read":0,"write":0}},"output":{"price":0}}},
                "api":{"chat-completions":{"base_url":"$STANDARD"}},"recommended_api":"chat-completions"}""",
            standard("native", input = "0.00", protocol = "responses"),
            standard("paid-free", input = "0.001"),
            standard("billable", output = "1e-500"),
            standard("string", input = "\"0\""),
            standard("boolean", output = "false"),
            standard("unknown", input = "null"),
            standard("missing").replace("\"price\":0", ""),
            standard("other-api", protocol = "messages", base = "$ROOT/anthropic/v1")
        )
        val models = OpenCodeCatalog.load(go = false) { go ->
            assertTrue(!go)
            """{"object":"list","data":[${entries.joinToString()}]}"""
        }
        assertEquals(
            listOf(
                OpenCodeModel(
                    "big-pickle", "Big Pickle", STANDARD, false, true, null, false,
                    context = 200_000, input = 160_000, output = 32_000, reasoning = true, temperature = true
                ),
                OpenCodeModel("native", "Free", "$STANDARD/responses", false, true, null, false)
            ),
            models
        )
    }

    @Test
    fun `untrusted metadata cannot invent limits or support or hide valid chat routes`() {
        val model = OpenCodeModel("valid", "Model", GO_OPENAI, true, false, null, false)
        fun parse(metadata: String) = goModels(
            """{"id":"valid","name":"Model","type":"chat",$metadata,
                "api":{"chat-completions":{"base_url":"$GO_OPENAI"}}}"""
        ).single()

        val invalid = parse(
            """"limit":{"context":"4096","input":0,"output":2147483648},
               "capabilities":{"reasoning":{"supported":"true","effort":["max"]},"temperature":1}"""
        )
        val unsupported = parse(
            """"limit":{"context":-1,"input":1.5,"output":512},
               "capabilities":{"reasoning":{"supported":false,"effort":["high"]},"temperature":false}"""
        )
        val supported = parse(
            """"capabilities":{"reasoning":{"supported":true,
               "effort":["none","minimal","high",null,2,true,{},"high","unknown","bad\nlabel"]}}"""
        )
        assertEquals(model, invalid)
        assertEquals(model.copy(output = 512, reasoning = false, temperature = false), unsupported)
        assertEquals(model.copy(reasoning = true, reasoningEfforts = listOf("none", "minimal", "high")), supported)
    }

    @Test
    fun `Go translates only known pinned text protocols to the Go chat completions base`() {
        val models = goModels(
            goEntry("claude-haiku-5-5", "messages", "$GO/anthropic/v1"),
            goEntry("gemini-4-argon", "interactions", "$GO/google/v1beta"),
            goEntry("other-gemini", "generate-content", "$GO/google/v1beta"),
            goEntry("wrong-plan", "messages", "$ROOT/anthropic/v1"),
            goEntry("wrong-protocol", "messages", "$GO/google/v1beta"),
            goEntry("unknown", "custom", "$GO/google/v1beta"),
            goEntry("no-text-in", "messages", "$GO/anthropic/v1", input = "image/png"),
            goEntry("no-text-out", "interactions", "$GO/google/v1beta", output = "audio/wav"),
            goEntry("no-modalities", "messages", "$GO/anthropic/v1").replace("modalities", "other"),
            goEntry("bad-native", "messages", "$GO/anthropic/v1").replace(
                "\"api\":{", """"api":{"responses":{"base_url":"https://evil.test"},"""
            )
        )
        assertEquals(listOf("claude-haiku-5-5", "gemini-4-argon", "other-gemini"), models.map { it.id })
        assertTrue(models.all { it.go && it.endpoint == GO_OPENAI && !it.free && it.training == null })
    }

    @Test
    fun `an additional advertised protocol must also match its plan even beside a valid native route`() {
        val native = standard("mixed").replace(
            "\"api\":{", """"api":{"messages":{"base_url":"$GO/anthropic/v1"},"""
        )
        assertTrue(OpenCodeCatalog.load(go = false) { """{"data":[$native]}""" }.isEmpty())
        val gemini = goEntry("gemini", "interactions", "$GO/google/v1beta").replace(
            "\"api\":{", """"api":{"generate-content":{"base_url":"$GO/google/v1beta"},"""
        )
        assertEquals(GO_OPENAI, goModels(gemini).single().endpoint)
    }

    @Test
    fun `neither native protocol accepts an alternate origin path or plan`() {
        val forged = listOf(
            STANDARD, "http://opencode.ai/inference/go/openai/v1",
            "https://opencode.ai.evil.test/inference/go/openai/v1",
            "https://opencode.ai@evil.test/inference/go/openai/v1", "$GO_OPENAI/", "$GO_OPENAI/responses",
            "$GO_OPENAI?key=attack", "$GO_OPENAI#other", "$GO_OPENAI/../v1"
        )
        for (protocol in listOf("chat-completions", "responses")) {
            forged.forEach { assertTrue(goModels(goEntry("model", protocol, it)).isEmpty()) }
            val rows = OpenCodeCatalog.load(go = false) {
                """{"data":[${standard("wrong", protocol = protocol, base = GO_OPENAI)}]}"""
            }
            assertTrue(rows.isEmpty())
        }
    }

    @Test
    fun `malformed or non-chat entries cannot poison a valid row or fake a privacy promise`() {
        val good = goEntry("valid", "chat-completions", GO_OPENAI)
        val models = goModels(
            "null", "42", "{}", good.replace("chat\"", "embedding\""),
            good.replace("valid", ""), good.replace("valid", "../bad"), good.replace("valid", "line\\nfeed"),
            good.replace("\"valid\"", "[]"), good.replace("\"$GO_OPENAI\"", "{}"),
            good.replace("\"api\":", """"go":{"training":"false"},"api":""")
        )
        assertEquals(listOf(OpenCodeModel("valid", "Model", GO_OPENAI, true, false, null, false)), models)
    }

    @Test
    fun `transport failures and invalid or ambiguous catalogs return no suggestions`() {
        val row = standard("model")
        val list = """{"data":[$row]}"""
        listOf(
            "", "[]", "not json", """{"data":{}}""", "{data:[$row]}", "$list trailing",
            list.replace("\"price\":0", """"price":2,"price":0"""),
            """{"other":${"[".repeat(64)}0${"]".repeat(64)},"data":[$row]}"""
        ).forEach { body -> assertTrue(OpenCodeCatalog.load(go = false) { body }.isEmpty()) }
        assertTrue(OpenCodeCatalog.load(go = true) { throw ProviderTransportException("offline") }.isEmpty())
        assertTrue(OpenCodeCatalog.load(go = false) { throw ProviderHttpException(302, "redirect") }.isEmpty())
    }

    private fun goModels(vararg entries: String): List<OpenCodeModel> = OpenCodeCatalog.load(go = true) {
        """{"object":"list","data":[${entries.joinToString()}]}"""
    }

    private fun goEntry(
        id: String,
        protocol: String,
        base: String,
        input: String = "text",
        output: String = "text"
    ): String = """
        {"id":"$id","name":"Model","type":"chat","modalities":{"input":["$input"],"output":["$output"]},
         "api":{"$protocol":{"base_url":"$base"}}}
    """

    private fun standard(
        id: String,
        input: String = "0",
        output: String = "0",
        protocol: String = "chat-completions",
        base: String = STANDARD
    ): String = """
        {"id":"$id","name":"Free","type":"chat","api":{"$protocol":{"base_url":"$base"}},
         "cost":{"text":{"input":{"price":$input},"output":{"price":$output}}}}
    """

    private companion object {
        const val ROOT = "https://opencode.ai/inference"
        const val STANDARD = "$ROOT/openai/v1"
        const val GO = "$ROOT/go"
        const val GO_OPENAI = "$GO/openai/v1"
    }
}
