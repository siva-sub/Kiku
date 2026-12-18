package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * ADR-0022 rule 3: provider egress has one socket choke point. Model downloads are the documented exception
 * (ADR-0001), and they live in the downloader, not behind a provider role.
 */
class EgressChokePointTest {

    @Test
    fun `only the gateway and the model downloader open network connections`() {
        val offenders = mainSources()
            .filter { file -> SOCKET_PATTERN.containsMatchIn(file.readText()) }
            .map { it.relativeTo(root()).invariantSeparatorsPath }
            .filterNot { it in ALLOWED }
            .sorted()

        assertEquals("network egress outside the gateway choke point", emptyList<String>(), offenders)
    }

    private fun mainSources(): List<File> = listOf("app", "core", "pipeline").flatMap { module ->
        File(root(), "$module/src/main").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
    }

    private fun root(): File {
        var directory = File("").absoluteFile
        while (!File(directory, "settings.gradle.kts").isFile) {
            directory = directory.parentFile ?: error("repository root not found")
        }
        return directory
    }

    private companion object {
        val SOCKET_PATTERN = Regex("""java\.net\.(HttpURLConnection|Socket|ServerSocket)|\.openConnection\s*\(""")

        val ALLOWED = setOf(
            "pipeline/src/main/java/com/kiku/pipeline/gateway/OpenAiCompatibleClient.kt",
            "pipeline/src/main/java/com/kiku/pipeline/model/HttpFetcher.kt"
        )
    }
}
