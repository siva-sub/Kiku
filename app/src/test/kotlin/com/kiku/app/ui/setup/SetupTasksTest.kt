package com.kiku.app.ui.setup

import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTasksTest {

    @Test
    fun networkClassesAreOfferedForAsrAndTextButNotEmbeddings() {
        assertTrue(supportedProviderClasses(Role.CHAT).contains(ProviderClass.NETWORK))
        assertTrue(supportedProviderClasses(Role.ASR).contains(ProviderClass.NETWORK))
        assertTrue(supportedProviderClasses(Role.NOTES).contains(ProviderClass.NETWORK))
        assertTrue(supportedProviderClasses(Role.SUGGESTIONS).contains(ProviderClass.NETWORK))
        assertFalse(supportedProviderClasses(Role.EMBEDDINGS).contains(ProviderClass.NETWORK))
    }

    @Test
    fun systemRecognizerIsAsrOnly() {
        assertTrue(supportedProviderClasses(Role.ASR).contains(ProviderClass.SYSTEM_RECOGNIZER))
        assertFalse(supportedProviderClasses(Role.NOTES).contains(ProviderClass.SYSTEM_RECOGNIZER))
    }

    @Test
    fun everyRoleKeepsOnDeviceAndLocalServer() {
        Role.entries.forEach { role ->
            val classes = supportedProviderClasses(role)
            assertEquals(ProviderClass.ON_DEVICE, classes.first())
            assertTrue(classes.contains(ProviderClass.LOCAL_SERVER))
        }
    }

    @Test
    fun setupExposesOneTaskPerProviderRole() {
        assertEquals(Role.entries.toSet(), setupTasks().map { it.role }.toSet())
    }
}
