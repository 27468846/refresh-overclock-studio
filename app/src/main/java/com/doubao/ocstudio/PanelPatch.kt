package com.doubao.ocstudio

/**
 * 面板驱动的两件事：
 *  1) 改某个档位符号（mode_xxxhz）里那 120 字节时序结构的前 22 字节（clock + 9 个 u16）
 *  2) 把「只认原厂档位」的白名单失败分支改成跳到最高档的处理块
 */
object PanelPatch {

    const val MOV_W0_1 = 0x52800020
    private const val CMP_W0_IMM = 0x7100001F
    private const val CMP_MASK = 0xFFC0001F.toInt()
    private const val B_COND = 0x54000000
    private const val B_COND_MASK = 0xFF000010.toInt()

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun put32(b: ByteArray, o: Int, v: Int) {
        b[o] = (v and 0xFF).toByte()
        b[o + 1] = ((v ushr 8) and 0xFF).toByte()
        b[o + 2] = ((v ushr 16) and 0xFF).toByte()
        b[o + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    /** struct { int clock; u16 hdisplay, hsync_start, hsync_end, htotal, hskew, vdisplay, vsync_start, vsync_end, vtotal; } */
    fun readTiming(ko: ByteArray, off: Int): IntArray {
        val t = IntArray(10)
        t[0] = le32(ko, off)
        for (i in 1..9) {
            val p = off + 4 + (i - 1) * 2
            t[i] = (ko[p].toInt() and 0xFF) or ((ko[p + 1].toInt() and 0xFF) shl 8)
        }
        return t
    }

    fun writeTiming(ko: ByteArray, off: Int, clock: Int, like: IntArray) {
        put32(ko, off, clock)
        for (i in 1..9) {
            val p = off + 4 + (i - 1) * 2
            ko[p] = (like[i] and 0xFF).toByte()
            ko[p + 1] = ((like[i] ushr 8) and 0xFF).toByte()
        }
    }

    class Hit(val patchOff: Int, val patchAddr: Long, val targetAddr: Long, val imm: Int)

    /**
     * 在函数体里找「cmp w0,#imm + b.cond」比较链，取 imm 最大的那条（= 最高档），
     * 链后面第一个 mov w0,#1 就是失败块。两种编译形态都要认：
     *  - b.cond 直接跳失败块：命中落进 cmp+2（处理块）
     *  - b.cond 跳处理块：命中落进失败块
     */
    fun findWhitelist(ko: ByteArray, elf: Elf, func: String): List<Hit> {
        val fo = elf.symbolOffset(func) ?: return emptyList()
        val size = elf.symbolSize(func)
        if (size < 8 || fo + size > ko.size) return emptyList()
        val base = elf.textBase(fo)
        val n = size / 4
        val ins = IntArray(n)
        for (i in 0 until n) ins[i] = le32(ko, fo + i * 4)

        class Link(val imm: Int, val target: Int, val at: Int)
        val chain = ArrayList<Link>()
        for (j in 0 until n - 1) {
            val w = ins[j]
            if (w and CMP_MASK != CMP_W0_IMM) continue
            val nxt = ins[j + 1]
            if (nxt and B_COND_MASK != B_COND) continue
            var imm19 = (nxt ushr 5) and 0x7FFFF
            if (imm19 and 0x40000 != 0) imm19 -= 0x80000
            chain.add(Link((w ushr 10) and 0xFFF, j + 1 + imm19, j))
        }
        if (chain.isEmpty()) return emptyList()
        val maxImm = chain.map { it.imm }.max()!!

        val out = ArrayList<Hit>()
        for (c in chain) {
            if (c.imm != maxImm) continue
            var fail = -1
            for (k in c.at + 1 until n) {
                if (ins[k] == MOV_W0_1) {
                    fail = k
                    break
                }
            }
            if (fail < 0) continue
            val handler = if (c.target == fail) c.at + 2 else c.target
            out.add(Hit(fo + fail * 4, base + fail * 4L, base + handler * 4L, c.imm))
        }
        return out
    }

    fun encodeB(from: Long, to: Long): Int {
        val delta = ((to - from) / 4).toInt()
        require(delta >= -0x2000000 && delta < 0x2000000) { "跳转距离超出 ±128MB" }
        return 0x14000000 or (delta and 0x3FFFFFF)
    }

    /** 返回改好的副本；不需要改（目标不高于现有一档）返回 null */
    fun patchKo(ko: ByteArray, targetFps: Int, log: MutableList<String>): ByteArray? {
        val elf = try {
            Elf(ko)
        } catch (t: Throwable) {
            log.add("  ELF 解析失败：${t.message}")
            return null
        }
        val modes = HashMap<Int, String>()
        for (k in elf.symbols.keys) {
            if (!k.startsWith("mode_") || !k.endsWith("hz")) continue
            val v = k.substring(5, k.length - 2).toIntOrNull() ?: continue
            modes[v] = k
        }
        if (modes.isEmpty()) {
            log.add("  没有 mode_*hz 符号，跳过")
            return null
        }
        val order = modes.keys.sorted()
        if (targetFps <= order.last()) {
            log.add("  目标 $targetFps 不高于现有最高 ${order.last()}，跳过")
            return null
        }
        val srcFps = order.last()
        val victim = if (order.size >= 2) order[order.size - 2] else order[0]
        val srcOff = elf.symbolOffset(modes[srcFps]!!) ?: return null
        val dstOff = elf.symbolOffset(modes[victim]!!) ?: return null
        val src = readTiming(ko, srcOff)
        val old = readTiming(ko, dstOff)
        val htotal = src[4]
        val vtotal = src[9]
        val clock = Math.round(targetFps.toDouble() * htotal * vtotal / 1000.0).toInt()
        val buf = ko.copyOf()
        writeTiming(buf, dstOff, clock, src)
        log.add("  ${modes[victim]}: clock ${old[0]} -> $clock  ($htotal x $vtotal = " +
            "${Math.round(clock * 1000.0 / (htotal.toDouble() * vtotal))} Hz)")

        for (func in arrayOf("mtk_panel_ext_param_set", "mode_switch")) {
            for (h in findWhitelist(buf, elf, func)) {
                val cur = le32(buf, h.patchOff)
                if (cur != MOV_W0_1) {
                    log.add("  $func: 补丁点 +0x${Integer.toHexString(h.patchOff)} 不是 mov w0,#1 " +
                        "(0x${Integer.toHexString(cur)})，跳过")
                    continue
                }
                val nb = encodeB(h.patchAddr, h.targetAddr)
                put32(buf, h.patchOff, nb)
                log.add("  $func: +0x${Integer.toHexString(h.patchOff)} " +
                    "0x${Integer.toHexString(cur)} -> 0x${Integer.toHexString(nb)} " +
                    "(比较上限 ${h.imm} Hz)")
            }
        }
        return buf
    }
}
