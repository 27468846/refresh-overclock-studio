package com.doubao.ocstudio

import java.io.File

/**
 * 不用 su -c（MT 管理器那类终端不认），改成起一个 su 进程，把脚本写进它的 stdin。
 */
object RootShell {

    fun run(script: String): String {
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        p.outputStream.use { out ->
            out.write(script.toByteArray(Charsets.UTF_8))
            out.flush()
        }
        val text = p.inputStream.bufferedReader().use { it.readText() }
        p.waitFor()
        return text
    }

    fun available(): Boolean = try {
        run("id\n").contains("uid=0")
    } catch (t: Throwable) {
        false
    }

    fun dumpPartition(name: String, dest: File): Boolean {
        val s = "dd if=/dev/block/by-name/$name of=${dest.absolutePath} bs=1M\nsync\n"
        run(s)
        return dest.exists() && dest.length() > 1024 * 1024
    }

    fun flash(src: File, partition: String): String {
        val s = "dd if=${src.absolutePath} of=/dev/block/by-name/$partition bs=1M\nsync\n"
        return run(s)
    }

    fun slotSuffix(): String = run("getprop ro.boot.slot_suffix\n").trim().replace("\n", "")
}
