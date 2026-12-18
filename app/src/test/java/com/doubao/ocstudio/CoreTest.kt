package com.doubao.ocstudio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {

    @Test
    fun lz4RoundTripNoisy() {
        val src = ByteArray(1 shl 20)
        for (i in src.indices) src[i] = ((i * 31) xor (i / 7)).toByte()
        val back = Lz4.unpack(Lz4.pack(src))
        assertArrayEquals(src, back)
    }

    @Test
    fun lz4RoundTripRepetitive() {
        val unit = "ABCDABCDABCD".toByteArray()
        val src = ByteArray(200_000)
        for (i in src.indices) src[i] = unit[i % unit.size]
        val frame = Lz4.pack(src)
        assertTrue("重复数据应该被压小", frame.size < src.size / 4)
        assertArrayEquals(src, Lz4.unpack(frame))
    }

    @Test
    fun lz4EmptyAndTiny() {
        assertEquals(0, Lz4.unpack(Lz4.pack(ByteArray(0))).size)
        val one = byteArrayOf(7)
        assertArrayEquals(one, Lz4.unpack(Lz4.pack(one)))
    }

    @Test
    fun branchEncoding() {
        // 真机反汇编验过的两个跳转
        assertEquals(0x17FFFFF2.toInt(), PanelPatch.encodeB(0xde0L, 0xda8L))
        assertEquals(0x14000079, PanelPatch.encodeB(0xe78L, 0x105cL))
    }

    @Test
    fun fpsMustRoundTripThroughFloat() {
        assertTrue(Engine.roundTripOk(167))
        assertTrue(Engine.roundTripOk(165))
        assertTrue(Engine.roundTripOk(176))
        assertFalse(Engine.roundTripOk(180))
        assertEquals(listOf(165, 167, 168), Engine.candidates(164, 168))
    }

    @Test
    fun timingWriteRead() {
        val ko = ByteArray(64)
        val t = intArrayOf(414040, 1080, 1110, 1120, 1132, 0, 2460, 2520, 2528, 2540)
        PanelPatch.writeTiming(ko, 8, 506049, t)
        val r = PanelPatch.readTiming(ko, 8)
        assertEquals(506049, r[0])
        assertEquals(1080, r[1])
        assertEquals(1132, r[4])
        assertEquals(2540, r[9])
    }

    @Test
    fun cpioParseSimpleNewc() {
        val name = "lib/modules/a.ko"
        val data = byteArrayOf(1, 2, 3, 4, 5)
        val hdr = StringBuilder("070701")
        val fields = intArrayOf(0, 0, 0, 0, 1, 0, data.size, 0, 0, 0, 0, name.length + 1, 0)
        for (f in fields) hdr.append(String.format("%08x", f))
        val out = java.io.ByteArrayOutputStream()
        out.write(hdr.toString().toByteArray(Charsets.US_ASCII))
        out.write(name.toByteArray())
        out.write(0)
        while (out.size() % 4 != 0) out.write(0)
        out.write(data)
        while (out.size() % 4 != 0) out.write(0)
        val buf = out.toByteArray()
        val entries = Cpio.entries(buf)
        assertEquals(1, entries.size)
        assertEquals(name, entries[0].name)
        assertEquals(data.size, entries[0].size)
        assertTrue(Cpio.contains(buf, entries[0].dataOffset, entries[0].size, "a.ko") == false)
        assertTrue(Cpio.contains(buf, 0, buf.size, "a.ko"))
    }
}
