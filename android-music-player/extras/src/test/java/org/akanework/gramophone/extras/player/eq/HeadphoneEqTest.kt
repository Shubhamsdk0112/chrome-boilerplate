/*
 *     Copyright (C) 2026 Gramophone yt-dlp importer contributors
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.extras.player.eq

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

class HeadphoneEqTest {

    private val hd600 = requireNotNull(
        HeadphoneList.parse(
            "Sennheiser HD 600\t-6.3\tL105,6.5,0.7;P125,-2.7,0.55;P8445,3.3,1.61;P522,0.7,1.02;P1298,-1.2,2.14;" +
                "H10000,-3.1,0.7;P3158,-1.8,3.67;P2166,0.9,3.32;P6639,2.2,5.82;P5433,-1.2,5.7",
        ),
    )

    @Test fun `curve matches the one AutoEq publishes`() {
        assertEquals(10, hd600.filters.size)
        assertEquals(6.29, hd600.gainAt(20.0, 44_100), 0.05)
    }

    @Test fun `never louder than the original`() {
        val loudest = (20..20_000 step 20).maxOf { hd600.gainAt(it.toDouble()) } + hd600.preampDb
        assertTrue("$loudest dB", loudest <= 0.1)
    }

    @Test fun `audio comes out changed by exactly the curve`() {
        val rate = 48_000
        for (hz in listOf(60.0, 1_000.0, 8_445.0)) {
            val engine = EqEngine(hd600, rate, 2)
            var left = 0.0
            var right = 0.0
            var before = 0.0
            for (i in 0 until rate) {
                val x = 0.25 * sin(2 * PI * hz * i / rate)
                val l = engine.process(x, 0)
                val r = engine.process(0.0, 1)
                if (i > rate / 2) { before += x * x; left += l * l; right += r * r }
            }
            assertEquals("$hz Hz", hd600.gainAt(hz, rate) + hd600.preampDb, 10 * log10(left / before), 0.05)
            assertEquals("channels stay apart", 0.0, right, 0.0)
        }
    }

    private fun buffer(bytes: Int): ByteBuffer = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)

    /** One second of a 1 kHz tone, both channels alike, [level] of full scale. */
    private fun tone(pcm: Pcm, level: Double, frames: Int = 48_000): ByteBuffer {
        val out = buffer(frames * 2 * pcm.bytes)
        for (i in 0 until frames) {
            val x = level * sin(2 * PI * 1_000 * i / 48_000)
            repeat(2) { put(out, pcm, x) }
        }
        out.flip()
        return out
    }

    private fun put(out: ByteBuffer, pcm: Pcm, x: Double) {
        when (pcm) {
            Pcm.INT16 -> out.putShort((x * 32_767).toInt().toShort())
            Pcm.INT24 -> (x * 8_388_607).toInt().let { out.put(it.toByte()).put((it shr 8).toByte()).put((it shr 16).toByte()) }
            Pcm.INT32 -> out.putInt((x * 2_147_483_647).toInt())
            Pcm.FLOAT -> out.putFloat(x.toFloat())
        }
    }

    private fun samples(pcm: Pcm, from: ByteBuffer): DoubleArray = DoubleArray(from.remaining() / pcm.bytes) {
        when (pcm) {
            Pcm.INT16 -> from.getShort() / 32_767.0
            Pcm.INT24 -> ((from.get().toInt() and 0xff) or ((from.get().toInt() and 0xff) shl 8) or (from.get().toInt() shl 16)) / 8_388_607.0
            Pcm.INT32 -> from.getInt() / 2_147_483_647.0
            Pcm.FLOAT -> from.getFloat().toDouble()
        }
    }

    private fun run(stream: EqStream, pcm: Pcm, input: ByteBuffer, wanted: HeadphoneProfile?): DoubleArray {
        val out = buffer(input.remaining())
        stream.process(input, out, wanted)
        assertEquals("takes everything", 0, input.remaining())
        out.flip()
        return samples(pcm, out)
    }

    @Test fun `every sample format is shaped alike`() {
        for (pcm in Pcm.entries) {
            val out = run(EqStream(48_000, 2, pcm), pcm, tone(pcm, 0.5), hd600)
            val peak = out.drop(48_000).maxOf { abs(it) }
            assertEquals("$pcm", hd600.gainAt(1_000.0, 48_000) + hd600.preampDb, 20 * log10(peak / 0.5), 0.05)
        }
    }

    @Test fun `without a correction not one bit changes`() {
        for (pcm in Pcm.entries) {
            val input = tone(pcm, 0.9)
            val out = buffer(input.remaining())
            val before = ByteArray(input.remaining()).also { input.duplicate().get(it) }
            EqStream(48_000, 2, pcm).process(input, out, null)
            assertArrayEquals("$pcm", before, out.array())
        }
    }

    @Test fun `switching in the middle of a song does not click`() {
        val stream = EqStream(48_000, 2, Pcm.FLOAT)
        val steady = run(stream, Pcm.FLOAT, tone(Pcm.FLOAT, 0.5), null)
        val step = (2 until steady.size step 2).maxOf { abs(steady[it] - steady[it - 2]) }
        for (wanted in listOf(hd600, null)) {
            val out = run(stream, Pcm.FLOAT, tone(Pcm.FLOAT, 0.5), wanted)
            assertTrue("$wanted", (2 until out.size step 2).all { abs(out[it] - out[it - 2]) <= step * 1.02 })
        }
        val after = run(stream, Pcm.FLOAT, tone(Pcm.FLOAT, 0.5), null)
        assertArrayEquals("back to the original", steady, after, 0.0)
    }

    @Test fun `too loud is held at the limit`() {
        val boost = HeadphoneProfile("boost", 6.0, listOf(EqFilter(EqFilter.Kind.PEAK, 1_000.0, 6.0, 1.0)))
        for (pcm in listOf(Pcm.INT16, Pcm.INT24, Pcm.INT32)) {
            val out = run(EqStream(48_000, 2, pcm), pcm, tone(pcm, 1.0), boost)
            assertEquals("$pcm", 1.0, out.max(), 1e-3)
            assertEquals("$pcm", -1.0, out.min(), 1e-3)
        }
    }

    @Test fun `filters above a low sample rate are left out`() {
        val engine = EqEngine(hd600, 16_000, 1)
        var last = 0.0
        repeat(16_000) { last = engine.process(if (it == 0) 1.0 else 0.0, 0) }
        assertTrue("settles", abs(last) < 1e-6)
    }

    @Test fun `broken lines are refused`() {
        assertNull(HeadphoneList.parse("no tabs"))
        assertNull(HeadphoneList.parse("X\t-1\tZ1,2,3"))
        assertNull(HeadphoneList.parse("X\t-1\tP1000,2"))
        assertNull(HeadphoneList.parse("X\t-1\tP1000,2,0"))
    }

    private val list = HeadphoneList(
        listOf(
            "Apple AirPods", "Apple AirPods Pro", "Apple AirPods Pro 2", "OnePlus Buds", "OnePlus Buds Pro",
            "Samsung Galaxy Buds2", "Samsung Galaxy Buds2 Pro", "Sony WH-1000XM5", "Sony WH-1000XM4", "Moondrop Aria",
            "realme Buds Air 6 Pro (ANC on)",
        ).joinToString("\n") { "$it\t-1\tP1000,1,1" },
    )

    @Test fun `search finds models by any words`() {
        assertEquals(11, list.size)
        assertEquals("Apple AirPods Pro", list.search("airpods pro").first())
        assertEquals(listOf("Sony WH-1000XM4", "Sony WH-1000XM5"), list.search("sony 1000xm"))
        assertTrue(list.search("  ").isEmpty())
        assertNotNull(list.find("Moondrop Aria"))
        assertNull(list.find("Moondrop"))
    }

    @Test fun `device names point at the right model or at none`() {
        assertEquals("Apple AirPods Pro", list.suggest("Nick's AirPods Pro"))
        assertEquals("Samsung Galaxy Buds2 Pro", list.suggest("Galaxy Buds2 Pro"))
        assertEquals("Samsung Galaxy Buds2", list.suggest("Galaxy Buds 2"))
        assertEquals("Sony WH-1000XM5", list.suggest("WH-1000XM5"))
        assertEquals("OnePlus Buds", list.suggest("OnePlus Buds"))
        assertEquals("realme Buds Air 6 Pro (ANC on)", list.suggest("realme Buds Air 6 Pro"))
        assertNull("a newer model", list.suggest("OnePlus Buds 4"))
        assertNull(list.suggest("Car Audio"))
        assertNull(list.suggest(""))
    }
}
