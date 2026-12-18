package com.doubao.ocstudio

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var logView: TextView
    private lateinit var infoView: TextView
    private lateinit var fpsInput: EditText
    private var analysis: Engine.Analysis? = null
    private var busy = false

    private val stockImg: File get() = File(filesDir, "vendor_boot_stock.img")
    private val outImg: File get() = File(filesDir, "vendor_boot_oc.img")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val scroll = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(pad, pad, pad, pad)
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))

        val title = TextView(this)
        title.text = "刷新率超频工作台"
        title.textSize = 20f
        col.addView(title)

        infoView = TextView(this)
        infoView.textSize = 12f
        infoView.setTextColor(0xFF9E9E9E.toInt())
        col.addView(infoView)

        fpsInput = EditText(this)
        fpsInput.inputType = InputType.TYPE_CLASS_NUMBER
        fpsInput.setText("176")
        fpsInput.hint = "目标刷新率"
        col.addView(fpsInput)

        col.addView(button("① 提取原厂 vendor_boot 并分析") { extractAndAnalyze() })
        col.addView(button("② 重新分析") { bg { doAnalyze() } })
        col.addView(button("查看可用档位") { showCandidates() })
        col.addView(button("③ 生成镜像") { buildImage() })
        col.addView(button("④ 刷入并重启") { flashAndReboot() })
        col.addView(button("回滚到原厂") { rollback() })
        col.addView(button("把新档位写进档位模块") { applyFpsList() })

        logView = TextView(this)
        logView.textSize = 11f
        logView.typeface = Typeface.MONOSPACE
        logView.setTextIsSelectable(true)
        col.addView(logView)

        setContentView(scroll)
        bg(false) { header() }
    }

    private fun button(text: String, action: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.setOnClickListener { action() }
        return b
    }

    private fun log(s: String) {
        ui.post { logView.append(if (s.endsWith("\n")) s else "$s\n") }
    }

    private fun toast(s: String) {
        ui.post { runCatching { AlertDialog.Builder(this).setMessage(s).setPositiveButton("好", null).show() } }
    }

    private fun bg(clear: Boolean = true, block: () -> Unit) {
        if (busy) {
            toast("上一个动作还没跑完")
            return
        }
        busy = true
        if (clear) ui.post { logView.text = "" }
        Thread {
            try {
                block()
            } catch (t: Throwable) {
                log("!! ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                busy = false
            }
        }.start()
    }

    private fun header() {
        log("设备：${Build.MANUFACTURER} ${Build.MODEL} / ${Build.DEVICE}")
        log("系统：Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        log("内核：${System.getProperty("os.version")}")
        log("root：${if (RootShell.available()) "可用" else "拿不到，先给 root"}")
        val slot = RootShell.slotSuffix()
        log("当前槽位：${if (slot.isEmpty()) "无 A/B" else slot}")
        val line = RootShell.run("dumpsys display | grep -m1 mActiveSfDisplayMode\n").trim()
        if (line.isNotEmpty()) log(line)
        val vsync = RootShell.run("dumpsys SurfaceFlinger | grep -m1 VSYNC\n").trim()
        if (vsync.isNotEmpty()) log(vsync)
    }

    private fun extractAndAnalyze() {
        bg {
            val slot = RootShell.slotSuffix()
            val part = "vendor_boot$slot"
            log("提取 $part -> ${stockImg.absolutePath}")
            if (!RootShell.dumpPartition(part, stockImg)) {
                log("!! 提取失败，检查 root 授权或分区名")
                return@bg
            }
            log("完成：${stockImg.length()} 字节（已作为回滚备份）")
            doAnalyze()
        }
    }

    private fun doAnalyze() {
        if (!stockImg.exists()) {
            log("还没有原厂镜像，先点 ①")
            return
        }
        log("读入镜像…")
        val bytes = stockImg.readBytes()
        log("大小 ${bytes.size} 字节")
        val a = Engine.analyze(bytes)
        analysis = a
        log("page=${a.pageSize}  ramdisk=${a.ramdiskSize}  cpio=${a.cpioEntries}  ko=${a.koCount}")
        if (a.panels.isEmpty()) {
            log("没找到面板驱动：这台可能不是 MTK panel ko 结构（骁龙要另做 dtbo 后端）")
            return
        }
        for (p in a.panels) {
            log("")
            log("面板模块 ${p.module.substringAfterLast('/')}")
            log("  现有档位 ${p.rates.joinToString("/")}")
            log("  htotal=${p.htotal} vtotal=${p.vtotal}")
            val c = Engine.candidates(p.maxFps)
            log("  能精确匹配的更高档 " + (if (c.isEmpty()) "（无）" else c.joinToString(" ")))
            if (c.size > 1) log("  建议 ${c[c.size - 1]}（最激进）或 ${c[c.size / 2]}（保守）")
        }
    }

    private fun showCandidates() {
        bg(false) {
            val max = analysis?.panels?.map { it.maxFps }?.max() ?: 144
            log("在 $max Hz 以上能精确匹配的档位：")
            log(Engine.candidates(max).joinToString("  "))
        }
    }

    private fun buildImage() {
        bg {
            if (!stockImg.exists()) {
                log("先点 ① 提取原厂镜像")
                return@bg
            }
            val fps = fpsInput.text.toString().trim().toIntOrNull()
            if (fps == null) {
                log("目标刷新率填个数字")
                return@bg
            }
            val raw = stockImg.readBytes()
            val r = Engine.build(raw, fps) { s -> log(s) }
            outImg.writeBytes(r.image)
            log("已生成 ${outImg.absolutePath} (${r.image.size} 字节)")
            log("下一步点 ④ 刷入并重启")
        }
    }

    private fun flashAndReboot() {
        bg {
            if (!outImg.exists()) {
                log("还没生成镜像")
                return@bg
            }
            if (!stockImg.exists()) {
                log("没有原厂备份，不给刷")
                return@bg
            }
            outImg.setReadable(true, false)
            val slot = RootShell.slotSuffix()
            val part = "vendor_boot$slot"
            log("写入 $part …")
            log(RootShell.flash(outImg, part).trim())
            log("5 秒后重启")
            Thread.sleep(5000)
            RootShell.run("sync\nreboot\n")
        }
    }

    private fun rollback() {
        bg {
            if (!stockImg.exists()) {
                log("没有备份，救不了")
                return@bg
            }
            stockImg.setReadable(true, false)
            val slot = RootShell.slotSuffix()
            val part = "vendor_boot$slot"
            log("回滚 $part …")
            log(RootShell.flash(stockImg, part).trim())
            log("完成，重启生效")
        }
    }

    private fun applyFpsList() {
        bg(false) {
            val a = analysis
            val fps = fpsInput.text.toString().trim().toIntOrNull()
            if (a == null || fps == null) {
                log("先分析，并填好目标刷新率")
                return@bg
            }
            val list = (a.panels.flatMap { it.rates } + fps).distinct().sorted().joinToString(",")
            log("目标档位表：$list")
            val d = "$"
            val script = StringBuilder()
            script.append("for f in /data/adb/modules/*/fpsList; do\n")
            script.append("  [ -f \"${d}f\" ] || continue\n")
            script.append("  echo '$list' > \"${d}f\"\n")
            script.append("  echo \"updated ${d}f\"\n")
            script.append("done\n")
            script.append("ls -l /data/adb/modules/*/fpsList 2>/dev/null\n")
            log(RootShell.run(script.toString()).trim())
            log("模块文件改完要重启一次")
        }
    }
}
