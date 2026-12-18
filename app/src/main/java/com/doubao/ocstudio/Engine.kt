package com.doubao.ocstudio

import java.security.MessageDigest

object Engine {

    data class PanelInfo(
        val module: String,
        val rates: List<Int>,
        val htotal: Int,
        val vtotal: Int,
        val topClock: Int
    ) {
        val maxFps: Int get() = rates.max()
    }

    data class Analysis(
        val pageSize: Int,
        val ramdiskSize: Int,
        val panels: List<PanelInfo>,
        val cpioEntries: Int,
        val koCount: Int
    )

    data class BuildResult(
        val image: ByteArray,
        val log: List<String>,
        val sha256: String,
        val ramdiskOld: Int,
        val ramdiskNew: Int
    )

    /**
     * 注入到设置里的刷新率必须是能「整数往返」的：
     * 系统把刷新率换成 float32 后做精确比较，180 会算成 179.99998，永远匹配不上，静默退回原刷新率。
     * 原厂自带的档位（120/144）不走这条路，不需要过这个检查。
     */
    fun roundTripOk(fps: Int): Boolean {
        if (fps <= 0) return false
        val period = Math.round(1e9 / fps)
        return (1e9 / period).toFloat() == fps.toFloat()
    }

    fun candidates(fromExclusive: Int, toInclusive: Int = 190): List<Int> =
        ((fromExclusive + 1)..toInclusive).filter { roundTripOk(it) }

    private fun isPanelKo(cpio: ByteArray, e: Cpio.Entry): Boolean {
        if (!e.name.endsWith(".ko")) return false
        return Cpio.contains(cpio, e.dataOffset, e.size, "mtk_panel_ext_param_set") &&
            Cpio.contains(cpio, e.dataOffset, e.size, "mode_144hz")
    }

    /** 读面板 ko 的档位表：fps -> clock，以及最高档的 htotal/vtotal */
    private fun readPanel(ko: ByteArray, name: String): PanelInfo? {
        val elf = try {
            Elf(ko)
        } catch (t: Throwable) {
            return null
        }
        val rates = HashMap<Int, Int>()
        for (k in elf.symbols.keys) {
            if (!k.startsWith("mode_") || !k.endsWith("hz")) continue
            val fps = k.substring(5, k.length - 2).toIntOrNull() ?: continue
            val off = elf.symbolOffset(k) ?: continue
            if (off + 22 > ko.size) continue
            rates[fps] = PanelPatch.readTiming(ko, off)[0]
        }
        if (rates.isEmpty()) return null
        val top = rates.keys.max()
        val topOff = elf.symbolOffset("mode_${top}hz") ?: return null
        val t = PanelPatch.readTiming(ko, topOff)
        return PanelInfo(name, rates.keys.sorted(), t[4], t[9], rates[top] ?: 0)
    }

    fun analyze(raw: ByteArray): Analysis {
        val vb = VendorBoot(raw)
        val cpio = Lz4.unpack(vb.ramdisk())
        val entries = Cpio.entries(cpio)
        val panels = ArrayList<PanelInfo>()
        var koCount = 0
        for (e in entries) {
            if (e.name.endsWith(".ko")) koCount++
            if (!isPanelKo(cpio, e)) continue
            val ko = cpio.copyOfRange(e.dataOffset, e.dataOffset + e.size)
            readPanel(ko, e.name)?.let { panels.add(it) }
        }
        return Analysis(vb.pageSize, vb.ramdiskSize, panels, entries.size, koCount)
    }

    fun build(raw: ByteArray, targetFps: Int, onLog: (String) -> Unit): BuildResult {
        val log = ArrayList<String>()
        fun say(s: String) {
            log.add(s)
            onLog(s)
        }
        require(roundTripOk(targetFps)) {
            "$targetFps Hz 过不了 float32 精确匹配，系统会静默退回，换一档"
        }
        val vb = VendorBoot(raw)
        say("镜像 ${raw.size} 字节  page=${vb.pageSize}  ramdisk=${vb.ramdiskSize}")

        val cpio = Lz4.unpack(vb.ramdisk())
        say("解出 ramdisk ${cpio.size} 字节")
        val entries = Cpio.entries(cpio)
        say("cpio 条目 ${entries.size}")

        val targets = entries.filter { isPanelKo(cpio, it) }
        say("识别到面板模块 ${targets.size} 个：" +
            targets.joinToString { it.name.substringAfterLast('/') })
        require(targets.isNotEmpty()) { "没找到面板驱动模块，这台机器可能不是 MTK 面板 ko 结构" }

        for (e in targets) {
            say(e.name)
            val ko = cpio.copyOfRange(e.dataOffset, e.dataOffset + e.size)
            val patched = PanelPatch.patchKo(ko, targetFps, log)
            if (patched == null) {
                say("  无需改动")
                continue
            }
            System.arraycopy(patched, 0, cpio, e.dataOffset, patched.size)
        }

        say("重新压缩 ramdisk…")
        val frame = Lz4.pack(cpio)
        say("压缩后 ${frame.size} 字节（原 ${vb.ramdiskSize}），需要 " +
            "${vb.requiredSize(frame.size)} / 分区 ${raw.size}")

        val img = vb.rebuild(frame)
        say("重建镜像 ${img.size} 字节，回读自校验…")
        val check = Lz4.unpack(frame)
        require(check.size == cpio.size) { "回读长度不一致，压缩器有问题，已中止" }
        var i = 0
        while (i < cpio.size) {
            if (check[i] != cpio[i]) error("回读校验失败 @0x${Integer.toHexString(i)}，已中止")
            i++
        }
        say("回读校验通过")

        val sha = MessageDigest.getInstance("SHA-256").digest(img)
            .joinToString("") { "%02x".format(it) }
        say("sha256 $sha")
        return BuildResult(img, log, sha, vb.ramdiskSize, frame.size)
    }
}
