package com.doubao.ocstudio

/**
 * LZ4 legacy frame（就是 Android vendor_boot 里 ramdisk 用的那种）：
 * magic 0x184D2204 + 若干个「4 字节长度 + 块数据」，最后 4 字节 0 结尾。
 * 块大小 8MB，块内是标准 LZ4 block 格式。
 */
object Lz4 {
    private const val BLOCK = 8 * 1024 * 1024
    private val MAGIC = byteArrayOf(0x02, 0x21, 0x4C, 0x18)

    private class Sink(cap: Int) {
        var buf = ByteArray(if (cap < 1024) 1024 else cap)
        var n = 0

        fun ensure(extra: Int) {
            if (n + extra <= buf.size) return
            var c = buf.size
            while (c < n + extra) c = c shl 1
            buf = buf.copyOf(c)
        }

        fun u8(v: Int) {
            ensure(1)
            buf[n++] = v.toByte()
        }

        fun bytes(b: ByteArray, off: Int, len: Int) {
            ensure(len)
            System.arraycopy(b, off, buf, n, len)
            n += len
        }

        fun le32(v: Int) {
            u8(v and 0xFF); u8((v ushr 8) and 0xFF); u8((v ushr 16) and 0xFF); u8((v ushr 24) and 0xFF)
        }

        fun result(): ByteArray = buf.copyOf(n)
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    fun unpack(src: ByteArray): ByteArray {
        require(src.size >= 8 && src[0] == MAGIC[0] && src[1] == MAGIC[1] &&
            src[2] == MAGIC[2] && src[3] == MAGIC[3]) { "不是 LZ4 frame（magic 不对）" }
        val out = java.io.ByteArrayOutputStream(src.size * 2)
        var i = 4
        while (i + 4 <= src.size) {
            val size = le32(src, i)
            i += 4
            if (size == 0) break
            val stored = size < 0
            val len = size and 0x7FFFFFFF
            require(i + len <= src.size) { "块长度越界 @$i" }
            if (stored) {
                out.write(src, i, len)
            } else {
                val dst = ByteArray(BLOCK + 64)
                val n = blockDecompress(src, i, len, dst)
                out.write(dst, 0, n)
            }
            i += len
        }
        return out.toByteArray()
    }

    private fun blockDecompress(src: ByteArray, off: Int, len: Int, dst: ByteArray): Int {
        var i = off
        val end = off + len
        var o = 0
        while (i < end) {
            val token = src[i].toInt() and 0xFF
            i++
            var lit = token ushr 4
            if (lit == 15) {
                while (true) {
                    val b = src[i].toInt() and 0xFF
                    i++
                    lit += b
                    if (b != 255) break
                }
            }
            require(o + lit <= dst.size) { "解压输出溢出（块超过 8MB？）" }
            System.arraycopy(src, i, dst, o, lit)
            i += lit
            o += lit
            if (i >= end) break
            val moff = (src[i].toInt() and 0xFF) or ((src[i + 1].toInt() and 0xFF) shl 8)
            i += 2
            var ml = token and 0x0F
            if (ml == 15) {
                while (true) {
                    val b = src[i].toInt() and 0xFF
                    i++
                    ml += b
                    if (b != 255) break
                }
            }
            ml += 4
            var start = o - moff
            require(start >= 0) { "匹配距离越界" }
            for (k in 0 until ml) dst[o++] = dst[start++]
        }
        return o
    }

    fun pack(src: ByteArray): ByteArray {
        val out = Sink(src.size / 2 + BLOCK)
        out.bytes(MAGIC, 0, 4)
        var pos = 0
        while (pos < src.size) {
            val len = Math.min(BLOCK, src.size - pos)
            val before = out.n
            out.le32(0)
            val bodyStart = out.n
            compressBlock(src, pos, len, out)
            val csize = out.n - bodyStart
            val b = out.buf
            if (csize >= len) {
                // 压不动就整块原样存
                out.n = bodyStart
                out.bytes(src, pos, len)
                val v = len or Int.MIN_VALUE
                b[before] = (v and 0xFF).toByte()
                b[before + 1] = ((v ushr 8) and 0xFF).toByte()
                b[before + 2] = ((v ushr 16) and 0xFF).toByte()
                b[before + 3] = ((v ushr 24) and 0xFF).toByte()
            } else {
                b[before] = (csize and 0xFF).toByte()
                b[before + 1] = ((csize ushr 8) and 0xFF).toByte()
                b[before + 2] = ((csize ushr 16) and 0xFF).toByte()
                b[before + 3] = ((csize ushr 24) and 0xFF).toByte()
            }
            pos += len
        }
        out.le32(0)
        return out.result()
    }

    private fun putLen(out: Sink, v: Int) {
        var l = v - 15
        while (l >= 255) {
            out.u8(255)
            l -= 255
        }
        out.u8(l)
    }

    private fun compressBlock(src: ByteArray, start: Int, len: Int, out: Sink) {
        val hash = IntArray(1 shl 16)
        val end = start + len
        val mflimit = end - 12
        val matchLimit = end - 5
        out.ensure(len + len / 255 + 64)
        var ip = start
        var anchor = start
        while (ip <= mflimit) {
            val seq = le32(src, ip)
            val h = (seq * -1640531535) ushr 16 and 0xFFFF
            val ref = hash[h]
            hash[h] = ip
            if (ref < start || ref >= ip || ip - ref > 0xFFFF || le32(src, ref) != seq) {
                ip++
                continue
            }
            var mlen = 4
            while (ip + mlen < matchLimit && src[ref + mlen] == src[ip + mlen]) mlen++
            val lit = ip - anchor
            val tokenAt = out.n
            out.u8(0)
            if (lit >= 15) putLen(out, lit)
            out.bytes(src, anchor, lit)
            val off = ip - ref
            out.u8(off and 0xFF)
            out.u8((off ushr 8) and 0xFF)
            val ml = mlen - 4
            if (ml >= 15) putLen(out, ml)
            out.buf[tokenAt] = (((if (lit >= 15) 15 else lit) shl 4) or
                (if (ml >= 15) 15 else ml)).toByte()
            ip += mlen
            anchor = ip
        }
        val lit = end - anchor
        val tokenAt = out.n
        out.u8(0)
        if (lit >= 15) putLen(out, lit)
        out.bytes(src, anchor, lit)
        out.buf[tokenAt] = ((if (lit >= 15) 15 else lit) shl 4).toByte()
    }
}
