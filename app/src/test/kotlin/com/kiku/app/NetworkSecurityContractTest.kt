package com.kiku.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The manifest and network-security resource carry the platform half of the local-server decision: Android
 * cannot express private ranges statically, so cleartext is broad here and the gateway policy is the strict
 * runtime guard. This test pins the split so a later edit cannot silently claim a narrower exemption.
 */
class NetworkSecurityContractTest {

    private val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
        .first { it.isFile }
    private val config = listOf(
        File("src/main/res/xml/network_security_config.xml"),
        File("app/src/main/res/xml/network_security_config.xml")
    ).first { it.isFile }
    private val android = "http://schemas.android.com/apk/res/android"

    @Test
    fun `the application installs the network security config`() {
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest)
        val application = document.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        assertEquals("@xml/network_security_config", application.getAttributeNS(android, "networkSecurityConfig"))
    }

    @Test
    fun `cleartext is broad at the platform layer and trust anchors are not weakened`() {
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(config)
        val base = document.getElementsByTagName("base-config").item(0) as org.w3c.dom.Element
        assertEquals("true", base.getAttribute("cleartextTrafficPermitted"))
        val certificates = document.getElementsByTagName("certificates")
        assertEquals(1, certificates.length)
        val anchor = certificates.item(0) as org.w3c.dom.Element
        assertEquals("system", anchor.getAttribute("src"))
        assertTrue(document.getElementsByTagName("domain-config").length == 0)
    }
}
