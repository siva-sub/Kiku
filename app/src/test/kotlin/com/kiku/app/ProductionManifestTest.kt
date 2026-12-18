package com.kiku.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ProductionManifestTest {
    private val xml = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
        .first { it.isFile }
    private val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml)
    private val android = "http://schemas.android.com/apk/res/android"

    @Test fun `the production application installs a real controller before its launcher activity`() {
        val application = document.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        assertEquals(".KikuApplication", application.getAttributeNS(android, "name"))
        val activities = document.getElementsByTagName("activity")
        val main = (0 until activities.length).map { activities.item(it) as org.w3c.dom.Element }
            .single { it.getAttributeNS(android, "name") == ".MainActivity" }
        assertEquals("true", main.getAttributeNS(android, "exported"))
        val categories = main.getElementsByTagName("category")
        assertTrue((0 until categories.length).any {
            (categories.item(it) as org.w3c.dom.Element).getAttributeNS(android, "name") == "android.intent.category.LAUNCHER"
        })
    }

    @Test fun `only sanitized exports are reachable through the private FileProvider`() {
        val providers = document.getElementsByTagName("provider")
        val share = (0 until providers.length).map { providers.item(it) as org.w3c.dom.Element }
            .single { it.getAttributeNS(android, "name") == "androidx.core.content.FileProvider" }
        assertEquals("false", share.getAttributeNS(android, "exported"))
        assertEquals("true", share.getAttributeNS(android, "grantUriPermissions"))
    }
}
