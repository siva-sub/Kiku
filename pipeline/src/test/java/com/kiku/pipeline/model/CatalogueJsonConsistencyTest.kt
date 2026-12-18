package com.kiku.pipeline.model

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `catalogue/models.json` is the registry snapshot behind the Kotlin entries. This test keeps the
 * two from drifting: a changed digest or size must be changed in both, and the verifier script then
 * checks the same values against Hugging Face.
 */
class CatalogueJsonConsistencyTest {

    private val root = listOf(File("../catalogue/models.json"), File("catalogue/models.json"))
        .first { it.exists() }

    @Test
    fun `every Kotlin pack and artifact appears in the registry snapshot`() {
        val document = JsonParser.parseString(root.readText()).asJsonObject
        assertEquals("2026-10-25", document.get("checkedOn").asString)
        val jsonPacks = document.getAsJsonArray("packs").associateBy { it.asJsonObject.get("id").asString }
        assertEquals(KikuCatalogue.packs.size, jsonPacks.size)

        KikuCatalogue.packs.forEach { catalogue ->
            val pack = catalogue.pack
            val json = jsonPacks[pack.id]
            assertTrue("missing ${pack.id} in catalogue/models.json", json != null)
            val objectPack = json!!.asJsonObject
            assertEquals(pack.slot.name, objectPack.get("slot").asString)
            assertEquals(pack.runtime.name, objectPack.get("runtime").asString)
            assertEquals(catalogue.defaultForSlot, objectPack.get("default").asBoolean)
            assertEquals(pack.experimental, objectPack.get("experimental").asBoolean)
            assertEquals(catalogue.residentBasis, objectPack.get("residentBasis").asString)

            val jsonArtifacts = objectPack.getAsJsonArray("artifacts").associateBy {
                it.asJsonObject.get("name").asString
            }
            assertEquals(pack.artifacts.size, jsonArtifacts.size)
            pack.artifacts.forEach { artifact ->
                val entry = jsonArtifacts[artifact.name]?.asJsonObject
                assertTrue("missing ${pack.id}/${artifact.name}", entry != null)
                val deliverable = artifact.deliverable
                assertEquals(deliverable.id, entry!!.get("id").asString)
                assertEquals(deliverable.sha256, entry.get("sha256").asString)
                assertEquals(deliverable.downloadBytes, entry.get("size").asLong)
                assertEquals(deliverable.pinnedUrl, entry.get("url").asString)
                assertEquals(deliverable.licence.shown.removeSuffix("-4.0").removeSuffix("-2.0"), entry.get("licence").asString
                    .removeSuffix("-4.0").removeSuffix("-2.0"))
                assertEquals(deliverable.credit, entry.get("credit").asString)
                assertEquals(deliverable.evidence, entry.get("evidence").asString)
                assertEquals(deliverable.licenceCheckedOn, entry.get("licenceCheckedOn").asString)
            }
        }
    }
}
