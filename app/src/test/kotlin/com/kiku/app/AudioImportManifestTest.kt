package com.kiku.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AudioImportManifestTest {
    private val xml = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
        .first { it.isFile }
    private val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml).documentElement
    private val main = manifest.elements("activity").single { it.android("name") == ".MainActivity" }

    @Test fun `single and multiple recorder shares resolve only for audio without storage permissions`() {
        for (action in listOf("SEND", "SEND_MULTIPLE")) {
            val send = filters(action).single()
            assertEquals("audio/*", send.elements("data").single().android("mimeType"))
            assertEquals("android.intent.category.DEFAULT", send.elements("category").single().android("name"))
        }
        assertTrue(manifest.elements("uses-permission").none {
            "STORAGE" in it.android("name") || "READ_MEDIA" in it.android("name")
        })
    }

    @Test fun `opening recorder files accepts content audio separately from session links`() {
        val data = filters("VIEW").map { it.elements("data").single() }
        assertEquals("session", data.single { it.android("scheme") == "kiku" }.android("host"))
        assertEquals("content", data.single { it.android("mimeType") == "audio/*" }.android("scheme"))
    }

    @Test fun `background import service is private and does not need a microphone`() {
        val service = manifest.elements("service").single { it.android("name") == ".files.ImportProgressService" }
        assertEquals("false", service.android("exported"))
        assertEquals("dataSync|mediaProcessing", service.android("foregroundServiceType"))
        assertTrue(manifest.elements("uses-permission").any { it.android("name") == "android.permission.WAKE_LOCK" })
    }

    private fun filters(action: String) = main.elements("intent-filter").filter { filter ->
        filter.elements("action").any { it.android("name") == "android.intent.action.$action" }
    }

    private fun Element.android(name: String) = getAttributeNS("http://schemas.android.com/apk/res/android", name)

    private fun Element.elements(tag: String): List<Element> = getElementsByTagName(tag).let { nodes ->
        (0 until nodes.length).map { nodes.item(it) as Element }
    }
}
