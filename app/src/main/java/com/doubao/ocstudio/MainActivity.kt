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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.content.SharedPreferences
import java.io.File

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var logView: TextView
    private lateinit var infoView: TextView
    private lateinit var fpsInput: EditText
    private lateinit var aiBase: EditText
    private lateinit var aiModel: EditText
    private lateinit var aiKey: EditText
    private lateinit var askInput: EditText
    private lateinit var autoAi: CheckBox
    private var analysis: Engine.Analysis? = null
    private var busy = false
    /** 给 AI 看的现场材料：分析结论 + 构建日志 + 运行时证据 */
    private val material = StringBuilder()
    private var lastBuildLog = ""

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

        // ---- AI 诊断 ----
        val prefs = getSharedPreferences("ai", MODE_PRIVATE)
        val aiTitle = TextView(this)
        aiTitle.text = "AI 诊断（OpenAI 兼容接口，默认英伟达）"
        aiTitle.textSize = 14f
        aiTitle.setPadding(0, (18 * density).toInt(), 0, 0)
        col.addView(aiTitle)

        aiBase = EditText(this)
        aiBase.hint = "接口地址，如 https://integrate.api.nvidia.com/v1"
        aiBase.setText(prefs.getString("base", Ai.DEFAULT_BASE))
        col.addView(aiBase)

        aiModel = EditText(this)
        aiModel.hint = "模型名，如 nvidia/nemotron-3.5-bolt-e4b"
        aiModel.setText(prefs.getString("model", Ai.DEFAULT_MODEL))
        col.addView(aiModel)

        aiKey = EditText(this)
        aiKey.hint = "API Key（已内置，可改）"
        aiKey.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val savedKey = prefs.getString("key", "") ?: ""
        val builtInKey = BuildConfig.NVAPI_KEY
        aiKey.setText(if (savedKey.isNotEmpty()) savedKey else builtInKey)
        col.addView(aiKey)

        askInput = EditText(this)
        askInput.hint = "想问 AI 的（可留空，用默认诊断）"
        col.addView(askInput)

        col.addView(button("AI 诊断当前结果") { aiDiagnose() })
        autoAi = CheckBox(this)
        autoAi.text = "自动 AI 诊断（分析完 / 生成完自动跑）"
        autoAi.isChecked = prefs.getBoolean("auto", true)
        autoAi.setOnCheckedChangeListener { _, v ->
            getSharedPreferences("ai", MODE_PRIVATE).edit().putBoolean("auto", v).apply()
        }
        col.addView(autoAi)

        col.addView(button("保存 AI 设置") {
            saveAi(aiBase.text.toString(), aiModel.text.toString(), aiKey.text.toString())
            toast("已保存")
        })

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

    /** 流式输出用：原样追加，不补换行 */
    private fun raw(s: String) {
        ui.post { logView.append(s) }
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
        material.setLength(0)
        material.append("设备：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" / ").append(Build.DEVICE).append('\n')
        material.append("系统：Android ").append(Build.VERSION.RELEASE)
            .append("，内核 ").append(System.getProperty("os.version")).append('\n')
        material.append("镜像：page=").append(a.pageSize).append(" ramdisk=").append(a.ramdiskSize)
            .append(" cpio=").append(a.cpioEntries).append(" ko=").append(a.koCount).append('\n')
        for (p in a.panels) {
            material.append("面板 ").append(p.module.substringAfterLast('/'))
                .append("：档位 ").append(p.rates.joinToString("/"))
                .append("，htotal=").append(p.htotal).append(" vtotal=").append(p.vtotal)
                .append("，最高 ").append(p.maxFps).append(" Hz\n")
        }
        autoAiIfWanted()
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
            val blog = StringBuilder()
            val r = Engine.build(raw, fps) { s -> blog.append(s).append('\n'); log(s) }
            lastBuildLog = blog.toString()
            material.setLength(0)
            material.append("目标刷新率：").append(fps).append(" Hz\n")
            material.append("构建日志：\n").append(lastBuildLog.take(4000)).append('\n')
            outImg.writeBytes(r.image)
            log("已生成 ${outImg.absolutePath} (${r.image.size} 字节)")
            log("下一步点 ④ 刷入并重启")
            autoAiIfWanted()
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

    // ---------------- AI ----------------

    private fun saveAi(base: String, model: String, key: String) {
        getSharedPreferences("ai", MODE_PRIVATE).edit()
            .putString("base", base.trim())
            .putString("model", model.trim())
            .putString("key", key.trim())
            .apply()
    }

    private fun aiCfg(): Ai.Cfg {
        val p = getSharedPreferences("ai", MODE_PRIVATE)
        val savedKey = (p.getString("key", "") ?: "").trim()
        val key = if (savedKey.isNotEmpty()) savedKey else BuildConfig.NVAPI_KEY
        return Ai.Cfg(
            p.getString("base", Ai.DEFAULT_BASE) ?: Ai.DEFAULT_BASE,
            p.getString("model", Ai.DEFAULT_MODEL) ?: Ai.DEFAULT_MODEL,
            key
        )
    }

    /** 分析/生成结束后自动问一次 AI；没 key 或关了开关就安静跳过 */
    private fun autoAiIfWanted() {
        if (!getSharedPreferences("ai", MODE_PRIVATE).getBoolean("auto", true)) return
        val cfg = aiCfg()
        if (cfg.key.isBlank()) {
            log("")
            log("（没配置 API Key，跳过自动诊断）")
            return
        }
        log("")
        log("—— 自动 AI 诊断 ——")
        runAi(cfg, "")
    }

    /** 现场证据：显示模式、VSYNC、dmesg 里的报错，都是排查刷新率问题最直接的几条。 */
    private fun deviceFacts(): String {
        val sb = StringBuilder()
        val slot = RootShell.slotSuffix()
        if (slot.isNotEmpty()) sb.append("当前槽位 ").append(slot).append('\n')
        val dm = RootShell.run("dumpsys display | grep -m1 mActiveSfDisplayMode\n").trim()
        if (dm.isNotEmpty()) sb.append(dm).append('\n')
        val vs = RootShell.run("dumpsys SurfaceFlinger | grep -m1 VSYNC\n").trim()
        if (vs.isNotEmpty()) sb.append(vs).append('\n')
        val ds = RootShell.run("dmesg | grep -i 'not support dst mode' | tail -n 3\n").trim()
        sb.append("not support dst mode 记录：").append(if (ds.isEmpty()) "无（白名单应是通的）" else ds).append('\n')
        val tail = RootShell.run("dmesg | grep -iE 'disp|dsi|lcm' | tail -n 15\n").trim()
        if (tail.isNotEmpty()) sb.append("最近显示相关内核日志：\n").append(tail).append('\n')
        return sb.toString()
    }

    private fun aiDiagnose() {
        val cfg = aiCfg()
        if (cfg.key.isBlank()) {
            toast("Key 没配置：把 Key 填进去点保存，或让打包时注入内置 Key")
            return
        }
        saveAi(aiBase.text.toString(), aiModel.text.toString(), aiKey.text.toString())
        val asked = askInput.text.toString().trim()
        bg {
            runAi(cfg, asked)
        }
    }

    /** 额度用完 / 没权限这类错误，别再重试，直接把原因摆出来 */
    private fun quotaLike(msg: String): Boolean =
        msg.contains("额度") || msg.contains("quota") || msg.contains("403") ||
            msg.contains("429") || msg.contains("Forbidden") || msg.contains("Authorization")

    /** 必须在后台线程跑 */
    private fun runAi(cfg: Ai.Cfg, askedIn: String) {
        val fps = fpsInput.text.toString().trim()
        val asked = askedIn
        log("收集现场数据…")
        val facts = runCatching { deviceFacts() }.getOrElse { "（拿不到 root 日志：${it.message}）\n" }
        val mat = StringBuilder()
        mat.append("目标刷新率：").append(if (fps.isEmpty()) "未填" else "$fps Hz").append('\n')
        mat.append(material.toString())
        if (material.isEmpty()) mat.append("（还没做过分析，先点 ①）\n")
        mat.append("\n运行时证据：\n").append(facts)
        val prompt = if (asked.isEmpty()) Ai.diagnosePrompt(mat.toString())
        else asked + "\n\n现场材料：\n" + mat.toString()
        log("发给 ${cfg.model} 分析，边输出边看…\n")
        var streamed = false
        var failed = false
        val text = runCatching {
            Ai.chat(cfg, prompt) { piece -> streamed = true; raw(piece) }
        }.getOrElse { e ->
            val msg = (e.message ?: "").trim()
            if (quotaLike(msg)) {
                failed = true
                log("AI 用不了：$msg")
                log("额度是按账号每 7 天算的，用完了只能等提示的时间恢复；想马上用就在上面换成自己的 key 或中转地址。")
                ""
            } else {
                log("流式失败（$msg），改非流式重试…")
                runCatching { Ai.chatOnce(cfg, prompt) }.getOrElse { e2 ->
                    failed = true
                    log("还是不行：${e2.message}")
                    ""
                }
            }
        }
        if (!failed && !streamed) log("\n" + text)
        log("\n—— AI 诊断结束 ——")
    }
}
