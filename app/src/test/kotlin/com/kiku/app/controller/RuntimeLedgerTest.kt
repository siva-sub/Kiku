package com.kiku.app.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RuntimeLedgerTest {

    @Test fun `cold preflight does not refuse reclaimable memory or weaken actual admission`() {
        val ledger = RuntimeLedger(4_000_000_000)
        val demand = mapOf("asr" to 700_000_000L)
        assertNull(ledger.admit("query", mapOf("qwen" to 1_000_000_000L)))
        assertNull(ledger.coldReason(demand))
        assertNotNull(ledger.admit("live", demand))
        ledger.release("query")
        assertNull(ledger.admit("live", demand))
        assertNotNull(ledger.coldReason(mapOf("oversize" to 8_000_000_000L)))
    }

    private val megabyte = 1_000_000L

    @Test
    fun `a 4 GB phone fits live speech plus one text model but not two text models`() {
        val ledger = RuntimeLedger(4_000_000_000)
        assertNull(ledger.admit("live", mapOf(
            "asr" to 682 * megabyte,
            "vad" to 3 * megabyte,
            "speaker" to 13 * megabyte
        )))
        assertNull(ledger.admit("query", mapOf("qwen" to 532 * megabyte)))
        assertNotNull(ledger.admit("notes", mapOf("second-qwen" to 532 * megabyte)))
    }

    @Test
    fun `a 2 GB phone reports the live speech stack unavailable instead of a silent downgrade`() {
        val ledger = RuntimeLedger(2_000_000_000)
        val reason = ledger.admit("live", mapOf("asr" to 682 * megabyte, "vad" to 3 * megabyte))
        assertNotNull(reason)
        assertEquals(0, ledger.residentBytes())
    }

    @Test
    fun `a pack shared by two owners is counted once`() {
        val ledger = RuntimeLedger(4_000_000_000)
        assertNull(ledger.admit("live", mapOf(
            "asr" to 682 * megabyte,
            "speaker" to 13 * megabyte
        )))
        assertNull(ledger.admit("query", mapOf(
            "speaker" to 13 * megabyte,
            "qwen" to 532 * megabyte
        )))
        assertEquals(682 * megabyte + 13 * megabyte + 532 * megabyte, ledger.residentBytes())
    }

    @Test
    fun `releasing a reservation frees the aggregate sum`() {
        val ledger = RuntimeLedger(3_000_000_000)
        assertNull(ledger.admit("query", mapOf("qwen" to 532 * megabyte)))
        ledger.release("query")
        assertEquals(0, ledger.residentBytes())
        assertNull(ledger.admit("embedding", mapOf("embedding" to 300 * megabyte)))
    }

}
