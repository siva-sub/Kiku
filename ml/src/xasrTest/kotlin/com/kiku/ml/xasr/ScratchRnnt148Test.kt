package com.kiku.ml.xasr

import com.google.gson.JsonParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

class ScratchRnnt148Test {
    @Test
    fun `ties stay blank and repeated IDs are not collapsed`() {
        val histories = mutableListOf<Pair<Int, Int>>()
        val decoder = ScratchGreedy148(4) { a,b -> histories += a to b; FloatArray(4) }
        assertTrue(decoder.step(FloatArray(4),0).ids.isEmpty())
        assertEquals(listOf(4 to 4), histories)
        val out = decoder.step(floatArrayOf(0f,0f,1f,0f),0)
        assertArrayEquals(intArrayOf(2,2,2,2),out.ids)
        assertTrue(out.reachedCap && out.nextWouldEmit)
        assertEquals(listOf(4 to 4,4 to 2,2 to 2,2 to 2,2 to 2),histories)
        decoder.reset()
        assertTrue(decoder.step(FloatArray(4),0).ids.isEmpty())
        assertEquals(4 to 4,histories.last())
    }

    @Test
    fun `fifth probe remains noncommitting even when next symbol outranks blank`() {
        val history = mutableListOf<Pair<Int, Int>>()
        val d = ScratchGreedy148(6, cap=1) { a,b ->
            history += a to b
            FloatArray(6).also { l -> if (b==6) l[1]=4f else if (b==1) l[2]=4f }
        }
        val x=d.step(FloatArray(6),0)
        assertArrayEquals(intArrayOf(1),x.ids)
        assertTrue(x.reachedCap && x.nextWouldEmit)
        val y=d.step(FloatArray(6),0)
        assertArrayEquals(intArrayOf(2),y.ids)
        assertTrue(y.reachedCap)
        assertFalse(y.nextWouldEmit)
        assertEquals(listOf(6 to 6,6 to 1,1 to 2), history)
    }

    @Test
    fun `native real replay matches each capped frame and its two cap diagnostics`() {
        val root=System.getProperty("kiku.rnnt148.fixture")
        assumeNotNull(root)
        val f=File(checkNotNull(root))
        val seal=JsonParser.parseString(pinned(File(f,"seal.json"),property("kiku.rnnt148.fixtureSha256")).decodeToString()).asJsonObject
        val wave=JsonParser.parseString(pinned(File(property("kiku.wave143.fixture"),"wave-seal.json"),seal.get("wave_seal_sha256").asString).decodeToString()).asJsonObject
        val x=le(pinned(File(property("kiku.portable146.fixture"),"portable.f32le"),seal.get("features_sha256").asString))
        val ref=le(pinned(File(f,"frames.i32le"),seal.get("frame_wire_sha256").asString))
        assertFalse(wave.get("held_opened").asBoolean || seal.get("held_opened").asBoolean)
        val count=wave.getAsJsonArray("samples_per_clip").map { (it.asInt+80)/160 }
        val native=ScratchRnnt148.GraphPin(File(property("kiku.rnnt148.acoustic")),49_922_882L,seal.get("expected_acoustic_graph_sha256").asString)
        val pred=File(property("kiku.rnnt148.predictor"));val pin=property("kiku.rnnt148.predictorSha256")
        val rng=Random(144148);val digest=MessageDigest.getInstance("SHA-256");val tails=mutableSetOf<Int>();var frames=0;var ids=0;var reached=0;var forced=0;var differences=0;var firstDivergence=-1
        val started=System.nanoTime()
        ScratchRnnt148.open(native,ScratchRnnt148.GraphPin(pred,pred.length(),pin)).use { s ->
            for (n in count) {
                var actual=0
                fun observe(batch: List<ScratchGreedy148.Frame>) {
                    for (r in batch) {
                        val w=intArrayOf(r.ids.size,if(r.reachedCap) 1 else 0,if(r.nextWouldEmit) 1 else 0,*r.ids.copyOf(4))
                        val ok=w.contentEquals(IntArray(7){ref.int});if(!ok){if(firstDivergence<0) firstDivergence=frames;differences++}
                        digest.update(le(ByteArray(28)).also { b -> w.forEach(b::putInt) }.array())
                        actual++;frames++;ids+=w[0];reached+=w[1];forced+=w[2]
                    }
                }
                var left=n;s.reset();tails.add(n%12)
                while(left>0){val p=minOf(rng.nextInt(1,101),left);observe(s.push(FloatArray(p*80){x.float}));left-=p;assertTrue(s.push(floatArrayOf()).isEmpty())}
                observe(s.finish());assertTrue(s.finish().isEmpty());assertEquals((n+3)/4,actual)
            }
            s.reset();assertTrue(s.finish().isEmpty())
        }
        val hash=hex(digest.digest());println("rnnt148 frames=$frames ids=$ids cap4=$reached next_would_emit=$forced differences=$differences first_diff_frame=$firstDivergence frame_i32le_sha256=$hash elapsed_ns=${System.nanoTime()-started}")
        assertTrue(!x.hasRemaining() && !ref.hasRemaining())
        assertEquals(153,count.size);assertEquals(46403,frames);assertEquals((0..11).toSet(),tails)
        assertEquals(0,differences);assertEquals(seal.get("frame_wire_sha256").asString,hash)
        assertEquals(seal.get("total_ids").asInt,ids);assertEquals(seal.get("frames_hit_cap").asInt,reached);assertEquals(seal.get("frames_next_would_emit").asInt,forced)
    }

    private fun property(s:String)=checkNotNull(System.getProperty(s))
    private fun le(v:ByteArray)=ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN)
    private fun hex(v:ByteArray)=v.joinToString(""){ (it.toInt() and 255).toString(16).padStart(2,'0') }
    private fun pinned(f:File,hash:String)=f.readBytes().also { assertEquals(hash,hex(MessageDigest.getInstance("SHA-256").digest(it))) }
}
