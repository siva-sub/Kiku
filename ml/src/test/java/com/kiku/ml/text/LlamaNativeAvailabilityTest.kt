package com.kiku.ml.text

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class LlamaNativeAvailabilityTest {
    @Test
    fun unitTestsRunWithoutTheAndroidSharedObjectAndSaySo() {
        // The JVM test classpath has no libkiku_llm.so. The wrapper must report that rather than throw.
        assertFalse(LlamaNative.available)
        assertNotNull(LlamaNative.loadFailure)
    }
}
