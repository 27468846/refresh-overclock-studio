package com.doubao.ocstudio

/** 只读 ELF64（小端）解析：够用就行，只取节区表和符号表 */
class Elf(private val d: ByteArray) {

    class Sec(val name: String, val type: Int, val addr: Long, val offset: Long, val size: Long, val link: Int)
    class Sym(val value: Long, val shndx: Int, val size: Long)

    val sections = ArrayList<Sec>()
    val symbols = HashMap<String, Sym>()

    init {
        require(d.size > 64 && d[0] == 0x7f.toByte() && d[1] == 'E'.code.toByte() &&
            d[2] == 'L'.code.toByte() && d[3] == 'F'.code.toByte()) { "不是 ELF" }
        require(d[4].toInt() == 2) { "不是 ELF64" }
        parse()
    }

    private fun parse() {
        val shoff = le64(0x28).toInt()
        val shentsize = le16(0x3A)
        val shnum = le16(0x3C)
        val shstrndx = le16(0x3E)
        if (shnum <= 0 || shentsize < 64) return
        for (i in 0 until shnum) {
            val o = shoff + i * shentsize
            if (o + 64 > d.size) break
            sections.add(Sec("", le32(o + 4), le64(o + 16), le64(o + 24), le64(o + 32), le32(o + 40)))
        }
        if (shstrndx <= 0 || shstrndx >= sections.size) return
        val shstr = sections[shstrndx]
        val strBase = shstr.offset.toInt()
        val strEnd = (shstr.offset + shstr.size).toInt()
        for (i in sections.indices) {
            val s = sections[i]
            val nameOff = le32(shoff + i * shentsize)
            sections[i] = Sec(cstr(strBase + nameOff, strEnd), s.type, s.addr, s.offset, s.size, s.link)
        }

        for (s in sections) {
            if (s.type != 2) continue
            if (s.link < 0 || s.link >= sections.size) continue
            val strs = sections[s.link]
            val syBase = strs.offset.toInt()
            val syEnd = (strs.offset + strs.size).toInt()
            val n = (s.size / 24).toInt()
            for (i in 0 until n) {
                val o = s.offset.toInt() + i * 24
                if (o + 24 > d.size) break
                val nmOff = le32(o)
                if (nmOff == 0) continue
                val name = cstr(syBase + nmOff, syEnd)
                if (name.isEmpty()) continue
                symbols[name] = Sym(le64(o + 8), le16(o + 6), le64(o + 16))
            }
        }
    }

    private fun le16(o: Int): Int = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(o: Int): Int = le16(o) or (le16(o + 2) shl 16)

    private fun le64(o: Int): Long = (le32(o).toLong() and 0xFFFFFFFFL) or (le32(o + 4).toLong() shl 32)

    private fun cstr(off: Int, limit: Int): String {
        if (off < 0 || off >= d.size) return ""
        var e = off
        val lim = Math.min(limit, d.size)
        while (e < lim && d[e] != 0.toByte()) e++
        return String(d, off, e - off, Charsets.UTF_8)
    }

    fun section(name: String): Sec? = sections.firstOrNull { it.name == name }

    /** 符号在文件里的偏移 */
    fun symbolOffset(name: String): Int? {
        val s = symbols[name] ?: return null
        if (s.shndx <= 0 || s.shndx >= sections.size) return null
        val sec = sections[s.shndx]
        return (sec.offset + (s.value - sec.addr)).toInt()
    }

    fun symbolSize(name: String): Int = (symbols[name]?.size ?: 0L).toInt()

    /** 文件偏移 -> 虚拟地址（只在 .text 里用） */
    fun textBase(fileOffset: Int): Long {
        val t = section(".text") ?: return 0
        return t.addr + (fileOffset - t.offset)
    }
}
