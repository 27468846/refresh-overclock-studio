package com.doubao.ocstudio

/** newc cpio 解析（ramdisk 就是一堆 cpio 拼的，只读不写） */
object Cpio {

    class Entry(val name: String, val dataOffset: Int, val size: Int)

    private fun hex(b: ByteArray, off: Int): Int {
        var v = 0
        for (k in 0 until 8) {
            val c = b[off + k].toInt()
            val d = when {
                c >= '0'.code && c <= '9'.code -> c - '0'.code
                c >= 'a'.code && c <= 'f'.code -> c - 'a'.code + 10
                c >= 'A'.code && c <= 'F'.code -> c - 'A'.code + 10
                else -> 0
            }
            v = (v shl 4) or d
        }
        return v
    }

    fun entries(buf: ByteArray): List<Entry> {
        val out = ArrayList<Entry>(2048)
        var i = 0
        while (i + 110 <= buf.size) {
            if (buf[i] != '0'.code.toByte() || buf[i + 1] != '7'.code.toByte() ||
                buf[i + 2] != '0'.code.toByte() || buf[i + 3] != '7'.code.toByte() ||
                buf[i + 4] != '0'.code.toByte() || buf[i + 5] != '1'.code.toByte()
            ) break
            val size = hex(buf, i + 6 + 8 * 6)
            val nameSize = hex(buf, i + 6 + 8 * 11)
            if (nameSize <= 1) break
            val name = String(buf, i + 110, nameSize - 1, Charsets.UTF_8)
            val dataOffset = (i + 110 + nameSize + 3) and 3.inv()
            out.add(Entry(name, dataOffset, size))
            if (name == "TRAILER!!!") break
            i = (dataOffset + size + 3) and 3.inv()
        }
        return out
    }

    fun contains(buf: ByteArray, off: Int, len: Int, needle: String): Boolean {
        val p = needle.toByteArray(Charsets.US_ASCII)
        val end = off + len - p.size
        val first = p[0]
        var i = off
        while (i <= end) {
            if (buf[i] == first) {
                var k = 1
                while (k < p.size && buf[i + k] == p[k]) k++
                if (k == p.size) return true
            }
            i++
        }
        return false
    }
}
