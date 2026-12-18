package com.doubao.ocstudio

/**
 * vendor_boot 镜像：header(1 页) + vendor ramdisk(LZ4) + 对齐填充 + dtb + 补零到分区大小。
 * 只认 page_size / vendor_ramdisk_size / dtb_size 三个字段，其余原样回抄。
 */
class VendorBoot(private val raw: ByteArray) {

    val pageSize: Int
    val ramdiskSize: Int
    val dtbSize: Int
    val tailOffset: Int
    val tailLen: Int
    val dtbOffset: Int
    val total: Int

    init {
        require(raw.size > 2400 && String(raw, 0, 8, Charsets.US_ASCII) == "VNDRBOOT") {
            "不是 vendor_boot 镜像（magic 不对）"
        }
        pageSize = le32(raw, 12).let { if (it == 0) 4096 else it }
        ramdiskSize = le32(raw, 24)
        dtbSize = le32(raw, 2100)
        require(pageSize >= 2048 && pageSize <= 65536) { "page_size 异常：$pageSize" }
        require(ramdiskSize > 0 && pageSize + ramdiskSize <= raw.size) { "ramdisk_size 异常：$ramdiskSize" }
        tailOffset = pageSize + ramdiskSize
        dtbOffset = align(tailOffset)
        tailLen = dtbOffset - tailOffset
        total = raw.size
    }

    private fun align(v: Int): Int = (v + pageSize - 1) / pageSize * pageSize

    fun ramdisk(): ByteArray = raw.copyOfRange(pageSize, pageSize + ramdiskSize)

    fun requiredSize(frameSize: Int): Int = align(align(pageSize + frameSize + tailLen) + dtbSize)

    fun rebuild(frame: ByteArray): ByteArray {
        val need = requiredSize(frame.size)
        require(need <= total) { "重建后 $need 字节，超过分区 $total 字节，放弃" }
        val out = ByteArray(total)
        System.arraycopy(raw, 0, out, 0, pageSize)
        writeLE32(out, 24, frame.size)
        System.arraycopy(frame, 0, out, pageSize, frame.size)
        System.arraycopy(raw, tailOffset, out, pageSize + frame.size, tailLen)
        val dtbAt = align(pageSize + frame.size + tailLen)
        System.arraycopy(raw, dtbOffset, out, dtbAt, dtbSize)
        return out
    }

    private fun writeLE32(b: ByteArray, o: Int, v: Int) {
        b[o] = (v and 0xFF).toByte()
        b[o + 1] = ((v ushr 8) and 0xFF).toByte()
        b[o + 2] = ((v ushr 16) and 0xFF).toByte()
        b[o + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
}
