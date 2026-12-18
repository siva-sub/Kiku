package com.kiku.ml.xasr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScratchFbank143Test {
    @Test
    fun publishesOnlyRightCompleteFramesAndFlushesTheTwoReflectedRows() {
        val pcm = broadband(560)
        val frontend = ScratchFbank143()
        assertTrue(frontend.push(pcm.copyOfRange(0, 279)).isEmpty())
        assertEquals(279, frontend.bufferedSamples)
        val first = frontend.push(pcm.copyOfRange(279, 280)).single()
        assertEquals(240, frontend.bufferedSamples)
        assertTrue(frontend.push(pcm.copyOfRange(280, 439)).isEmpty())
        assertEquals(399, frontend.bufferedSamples)
        val second = frontend.push(pcm.copyOfRange(439, 560)).single()
        val reflected = frontend.finish()
        assertEquals(2, reflected.size)
        assertEquals(0, frontend.bufferedSamples)
        assertGolden(OPEN_AND_EOF, arrayOf(first, second) + reflected)
    }

    @Test
    fun matchesLhotseWhenPowerIsConcentratedAboveTheMelCutoffAndAtOneKilohertz() {
        val pcm = FloatArray(400) { i ->
            (0.103 + 0.48 * StrictMath.sin(2 * Math.PI * i / 16) +
                0.26 * StrictMath.sin(2 * Math.PI * i * 31 / 64)).toFloat()
        }
        val frontend = ScratchFbank143()
        assertGolden(HIGH_CUTOFF, frontend.push(pcm) + frontend.finish())
    }

    @Test
    fun matchesLhotseAtTheNumericallySensitiveFootOfAMelTriangle() {
        val pcm = FloatArray(440) { i -> (0.71 * StrictMath.sin(2 * Math.PI * 5484.375 * i / 16_000)).toFloat() }
        val live = ScratchFbank143().push(pcm)
        assertEquals(2, live.size)
        // Bin 69 isolates the triangle foot; weak off-tone bins also involve FFT cancellation.
        assertEquals(1.22858906f, live[1][69], 1e-4f)
    }

    @Test
    fun minimumUsableClipMatchesLhotseAndVeryQuietNonzeroPcmUsesTheMelFloor() {
        val frontend = ScratchFbank143()
        assertTrue(frontend.push(broadband(140)).isEmpty())
        assertGolden(MINIMUM, frontend.finish())

        val quiet = broadband(440).also { pcm ->
            for (i in pcm.indices) pcm[i] *= 1e-7f
        }
        frontend.reset()
        val rows = frontend.push(quiet) + frontend.finish()
        assertEquals(3, rows.size)
        for (row in rows) assertArrayEquals(FloatArray(80) { -15.942385f }, row, 0f)
    }

    @Test
    fun arbitraryPacketsHaveIdenticalRowsAndBoundedOverlapEvenIfTheCallerReusesArrays() {
        val pcm = broadband(32_017)
        val batch = ScratchFbank143()
        val expected = batch.push(pcm) + batch.finish()
        val frontend = ScratchFbank143()
        val packetSizes = intArrayOf(1, 78, 80, 2, 119, 160, 159, 511, 640, 8193, 0)
        var consumed = 0
        var packet = 0
        var emitted = 0
        while (consumed < pcm.size) {
            val end = minOf(pcm.size, consumed + packetSizes[packet++ % packetSizes.size])
            val input = pcm.copyOfRange(consumed, end)
            for (row in frontend.push(input)) {
                assertArrayEquals(expected[emitted++], row, 0f)
                row.fill(Float.NaN)
            }
            input.fill(Float.NaN)
            assertEquals(if (end < 280) 0 else 1 + (end - 280) / 160, emitted)
            assertTrue(frontend.bufferedSamples in 0..399)
            consumed = end
        }
        for (row in frontend.finish()) assertArrayEquals(expected[emitted++], row, 0f)
        assertEquals((pcm.size + 80) / 160, emitted)
        assertEquals(0, frontend.bufferedSamples)
        assertTrue(frontend.finish().isEmpty())
    }

    @Test
    fun eofFrameCountRoundsAtHalfHopsIncludingWhenNoFrameCanPublishLive() {
        for (n in listOf(0, 1, 79, 140, 239, 240, 279, 280, 399, 400, 439, 440, 1_840, 2_000, 2_040)) {
            val frontend = ScratchFbank143()
            val live = frontend.push(broadband(n))
            val final = frontend.finish()
            assertEquals("live at $n samples", if (n < 280) 0 else 1 + (n - 280) / 160, live.size)
            assertEquals("total at $n samples", (n + 80) / 160, live.size + final.size)
            assertTrue(final.size <= 2)
        }
    }

    @Test
    fun unsupportedShortClipsFailAtEofAndResetDiscardsOpenAndClosedState() {
        val frontend = ScratchFbank143()
        for (n in listOf(80, 119, 120, 139)) {
            assertTrue(frontend.push(broadband(n)).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { frontend.finish() }
            assertEquals(0, frontend.bufferedSamples)
            assertTrue(frontend.finish().isEmpty())
            assertThrows(IllegalStateException::class.java) { frontend.push(broadband(280)) }
            frontend.reset()
        }
        assertEquals(1, frontend.push(broadband(320)).size)
        frontend.reset()
        assertEquals(0, frontend.bufferedSamples)
        assertTrue(frontend.push(broadband(140)).isEmpty())
        assertGolden(MINIMUM, frontend.finish())
        assertThrows(IllegalStateException::class.java) { frontend.push(FloatArray(0)) }
    }

    @Test
    fun rejectsNonfinitePacketsWithoutConsumingTheirValidPrefix() {
        val frontend = ScratchFbank143()
        val pcm = broadband(280)
        frontend.push(pcm.copyOfRange(0, 200))
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val input = broadband(641).also { it[it.lastIndex] = bad }
            assertThrows(IllegalArgumentException::class.java) { frontend.push(input) }
            assertEquals(200, frontend.bufferedSamples)
        }
        val expected = ScratchFbank143().push(pcm).single()
        assertArrayEquals(expected, frontend.push(pcm.copyOfRange(200, 280)).single(), 0f)
    }

    private fun broadband(size: Int): FloatArray {
        var state = 143
        return FloatArray(size) {
            state = 1_664_525 * state + 1_013_904_223
            ((state ushr 16) - 32_768) / 65_536f + 0.125f
        }
    }

    private fun assertGolden(encoded: String, actual: Array<FloatArray>) {
        val buffer = ByteBuffer.wrap(Base64.getMimeDecoder().decode(encoded)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(buffer.remaining() / (80 * Float.SIZE_BYTES), actual.size)
        actual.forEachIndexed { i, row ->
            assertArrayEquals("frame $i", FloatArray(80) { buffer.float }, row, 1e-4f)
        }
    }

    private companion object {
        // Golden feature rows (not audio), little-endian float32. Generated from the signals above with
        // Lhotse 1.33.0 Fbank(FbankConfig(num_filters=80)).extract(pcm, 16000), Torch 2.4.1+cpu, one thread.
        const val OPEN_AND_EOF = """
            n+O/wMrblcCYJojAPDmNwEbmU8Bm8g3AoMmBv+4Grb+6gyjAKCBawPREK8DflgnA09vAv/JLxL+3OQbAjCI3wPAQNcCP1yPAShYM
            wIXwkT4kHYE/6w3hvk6l7L8j+yi+622dPyUKBEBbFiI/Q8O1P/Uguj8014o/ulaKP7eOST+yjRtAtWe8P3LoPT+2ZtM/LgY1QIvd
            GEAMHwtAYcDmPxM5H0CQQE5AFO7rP/JV3z8tiy5A2u8uQNDTPkDG3DZA5vlbQOKEVkC4fhVAsmx0QLRYjUBuP35AJzCAQJK1ZkC5
            wixAsOt+QJujX0Ca635A3pyqQMUupkBtTKFAfEqAQJsenEBrUrZAQ+bGQLu/j0BzYItAdQe7QH8Pp0DxkqZA9kiQQMfHrEBv57hA
            FBumQH/aoUBLuqFAKZOyQFCKv0CcQcDAmozGwJMPt8CUyYzAgJhJwEyUFsAR/CXAkvNBwFs3DsC+UM6/+ruZv5C3jr+ugIS/TON2
            vywpdL/y01K/7VY5v/q6h7/294y/EzFhPSKFEb8dfJW/ZsKbPszd2D+EPeI/a8EWQH/IlD+cyJq/a2ktPzyoxj6/eP8/KpU8QDXB
            GUBiBPM/yDTjP9gXIkCIzu4/zCMfQH0+LkD2LltAKF1KQKrxOkCscwZAbQP7P+6vGkD7nHBAGCd9QE4kRkDnWzBA+tobQPjdUkD4
            3n5AMTB1QI/GO0B0HU5AOniCQJg2YUA3oIdA9oBIQN4ZaUAy8IlAMtuHQC3VhUAl4o1AG0q5QLjWtUBkj49AtmuVQHUui0Aa9qBA
            nXOTQLLto0CaAHhAhEvDQJg2xkDtR79ApByxQPSPmkAng75A8kyiQBk5A8GSwRPB9jrVwGzqlcDcyIfA0d2DwIkOfcAxhZu/W2rL
            vggbjb682RW/67mxv9j0oL/67dK/ECtcwLBKr7/i3aC//1YJwNZ4tb/SW2c+9rjPPhWOlb64wfI/IlMMQJydCj/s/IA/VWd5vxVl
            o71KJoQ/HHvzP9PZRECzn0VAJTuSP03jAUCCG8o/Z0CpP0UNuD8l2xNAO0GcPytMGkD9YClAERwlQNHbRkDgOD1AjA1WQAGCWkDD
            WgtA/GNzQG6Af0CeDE5AcZx4QOOskUADYIBA91NtQCyxREAP4GRA8lB9QBN7gUCpD3ZAE4dnQI6SiEAQWaBA9EquQLwmnEDau5VA
            m/2jQEk5oEBbqZ5AmgeaQMY/k0B6jJ1A4yeaQDjKokAs5LFA/iuxQLe4o0AHUqtAXUOhQAMWtEBZXMBAUIj4wOAd5sC1vAPBIN6T
            wFHDT8AyRwnA15VJv3aChb4wWqu/YJVAwBkNB8D+YVK/kmGtvyWaUcCyKY/AcEsewODVCcAVa7898wpKP3mnGb3d3aA93BhaP267
            WT46K7c/jcOXPuLVxz7bxBHAnESIwG6Iu78h3GY9GLjDPyrU0z+11f8/Q+r/PwUbAUBGkRxAz5wAQCi2mz9aJt0/ufUWQCn/BkBQ
            VydAwklWQBPgeUA2+vU/KbTFPpVejD/ot4xAFmamQIDALEA2MnNAMqaGQGpHTEA1TFVAxwt1QJj0dkD51JZAvV1fQDjLXEDy5l9A
            eS+NQO1juUCQeLBAm3ikQE1voUAJJqtAzPe1QFs7qUA9frtAZQmMQEq9mkBh8ItAeDygQGPGx0DTG7NA5aazQDotsEB+B7pASwbF
            QItKxUA=
        """
        const val HIGH_CUTOFF = """
            yFzCwC0ftsDtarLAKuiowI5wncDzM5LATEGDwJEXc8Aes2TAAwNUwE6nQcDRJzHA0LUgwAYIEsDqWQHAA+zXvxtRtr/6Xpu//Clu
            vzKEI7/O7CW+oLo8Pa5qBj8S0oQ/+GDHP05hJUAZYIRAUdKsQCAltUA33oNApoIrQBMD7z+mOLU/fEF6P8eFMD/2ddk+iqVoPg/M
            vzopgTu+UImyvhwX4r7K+ye/CPI2v44uZL+gl3u/4uOJv/dhmr/m6aa/YZOzv8ZSwL9eCsq/4pXZv8jk5L/RBPC/t7X8v+/fBMDN
            4QrA4EsRwAkWGMD3Ph/AxfwlwO4xLsD+0zXAzSE/wE+ASMAkDlPA3PpewOXDa8AEZ3zApl2HwOMgk8D+56LA0OC5wMZt4cBrBwfB
            g1jIwATemsCDPnLA/dsywHjcwb8Zx8/AgoTowDEV+MCPifnAL8nzwCC+68DmWuPAf0LdwEIx1cBetc7A4rfJwIy5wcCqALrAdN21
            wHskr8BTt6LA752cwEzOk8A2wofACi+AwIAuWMCc/EnAXS80wDlgB8CRZQLAHpT9vgHoVEAsI7pAldO4QEO6K0B4QjC/eTi+v+q7
            7b+sKwfATKkawLqQKMBAnTbAvRFDwOYSS8Aaa1HAoFhTwEd5XcCMN17AoIhlwPaaZsAnfmfAztVqwE08bMAO+2zAQi5twHisa8AB
            82zA66BrwGOXacDX/WfAaj5mwDhLY8AOMGDANPJcwFFTWcAFg1TAWmpQwJegSsA4gkXAbzo/wKZ/OMARgzHAB7kowKwDIcDoMBfA
            PJwMwCElAcCP7+i/NHPMv2l/q7/2QIW/Cq8vv1p8er4W/Ko+NGOnPw0J2sAQTKbASbGZwCbNksAiH4nAyr5+wFn/YsCjhk/AwhND
            wJ5aMMAdCSDAIbsPwKD2/L9oP9+/8gO9vzFwk7+mMWG/dY4jv9vyv747oHe9k2nZPjQkJz9mq48/9IjWP0kmD0BwTklAPh+cQHmz
            p0C0mZpANUiWQLwzWECVMi1A7d0PQD1R7j8PZcw/FoKwP4pUnD9Js4U//JVnP76FSj8xUUA/nMAYP+8kGT/a/Pk+T63tPv5h4z7Y
            F8o+z8DBPsKjuz6U6Lc+4+TDPmRWuz5V38U+FQLVPkUc4j4F3PA+gO8DP5tDED+eih0/i9QrPxoHPz/GpE8/OIxmP28mez+KKoo/
            SX+XP7+opT9rCbc/spnGP/ss2j9zUu8/yCgDQG7ED0AHFx5A4XcuQCWlQUDlWFhAhVh0QAj3jEADE6tA
        """
        const val MINIMUM = """
            GLKPwBM5acBA7IfARAKLwPQIacC8QDjAHCgawEEOlL/l9am/S+MuwJRSAcCM1JS/jJS6v0xpD8A+Evq/1k6rv/uMl792XrG/jUUV
            v8TnST+0Gd8+kLLLv2P/sr9ML5Y+S5/QPz1e2T/1y4c+MaVjPxjD2D8oSfg/g52rP0ITST9iBf0/74bVPzN2+D5g0OA/S2suQBp7
            D0BwhRJAq8QgQLFNM0DtPEFApNVBP5ZXCT+7LUVA1jsQQKqQPUCASjFAkudPQJOqYECI0BVAAWpwQMpRlEAXmIBA4mOCQIBGWECN
            BlhAsVqIQJAGT0CoXXVA7fqnQJeMpUAYmKNA65ScQCLJmUATArJAbo/JQGRecUAcfZFASYauQGoBrEAAj5JA98iMQKSbq0CTf7BA
            uNmlQEFclUDA7ZpAOhe0QEiQwkA=
        """
    }
}
