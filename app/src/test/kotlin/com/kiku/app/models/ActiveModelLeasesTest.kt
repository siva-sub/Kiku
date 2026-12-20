package com.kiku.app.models

import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveModelLeasesTest {
    @Test fun finishedMeetingsReleaseHandlesAndShutdownStillClosesBorrowers() {
        val pack = ModelPack("vad", "VAD", SlotName.VAD, ModelRuntime.SILERO_VAD, emptyList())
        var releases = 0
        val leases = ActiveModelLeases()
        fun loan() = leases.acquire { ModelPackLease(pack, emptyMap()) { releases++ } }
        repeat(100) {
            val open = requireNotNull(loan())
            assertEquals(1, leases.count)
            open.close()
            open.close()
            assertEquals(0, leases.count)
        }
        val last = requireNotNull(loan())
        leases.close()
        last.close()
        assertNull(loan())
        assertEquals(101, releases)
    }
}
