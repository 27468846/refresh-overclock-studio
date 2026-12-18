package com.doubao.ocstudio

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * 走 OpenAI 兼容接口（默认 NVIDIA integrate.api.nvidia.com），把设备+分析日志丢给模型诊断。
 * 只依赖 JDK 自带的 HttpURLConnection，不引三方库。
 */
object Ai {

    const val DEFAULT_BASE = "https://integrate.api.nvidia.com/v1"
    const val DEFAULT_MODEL = "nvidia/nemotron-3.5-bolt-e4b"

    /** 模型降级链：第一个挂了自动换下一个；和编译台一致 */
    val DEFAULT_CHAIN = listOf(
        "nvidia/nemotron-3.5-bolt-e4b",
        "nvidia/nemotron-3.5-lightning-30b-a3b"
    )

    const val DEFAULT_SYSTEM =
        "你是一个安卓显示驱动调试工程师。用户在做 MTK 平台 vendor_boot 里 panel ko 的刷新率超频，" +
        "方法是在 mode_XXXhz 结构前 22 字节（clock,hdisplay,hsync_start,hsync_end,htotal,hskew," +
        "vdisplay,vsync_start,vsync_end,vtotal）里改 clock，并把 mtk_panel_ext_param_set / mode_switch " +
        "里的失败分支跳过去。已知坑：只改 clock 不改白名单会触摸失效，dmesg 出现 " +
        "not support dst mode；SurfaceFlinger 用 float32 比较帧率，180 会变成 179.99998 从而不可达。" +
        "请用中文、短句、给具体数字，不要客套，不要重复用户已知的内容。"

    class Cfg(val base: String, val model: String, val key: String, val system: String = DEFAULT_SYSTEM)

    /** 流式对话，onDelta 收到增量文本；模型链里第一个挂了自动降级。失败抛异常，消息可直接给人看。 */
    fun chat(cfg: Cfg, prompt: String, onDelta: (String) -> Unit = {}): String {
        if (cfg.key.isBlank()) throw IllegalStateException("还没填 API Key")
        val base = cfg.base.trim().ifEmpty { DEFAULT_BASE }.trimEnd('/')
        val models = if (cfg.model.isBlank()) DEFAULT_CHAIN else listOf(cfg.model.trim())
        var lastErr: Throwable? = null
        for (m in models) {
            try {
                return callOnce(base, m, cfg, prompt, onDelta)
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        throw lastErr ?: IllegalStateException("模型调用失败")
    }

    private fun callOnce(
        base: String, model: String, cfg: Cfg, prompt: String, onDelta: (String) -> Unit
    ): String {
        val url = URL("$base/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 180000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("Authorization", "Bearer ${cfg.key.trim()}")
        }
        val body = JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("temperature", 0.2)
            put("max_tokens", 2048)
            put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", cfg.system))
                put(JSONObject().put("role", "user").put("content", prompt))
            })
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = (conn.errorStream ?: conn.inputStream)?.use {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
                } ?: ""
                throw IllegalStateException("HTTP $code ${err.take(400)}")
            }
            val sb = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload == "[DONE]") break
                    val ready = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                    val choices = ready.optJSONArray("choices") ?: continue
                    if (choices.length() == 0) continue
                    val delta = choices.optJSONObject(0)?.optJSONObject("delta") ?: continue
                    val piece = delta.optString("content", "")
                    if (piece.isNotEmpty()) {
                        sb.append(piece)
                        onDelta(piece)
                    }
                }
            }
            if (sb.isEmpty()) throw IllegalStateException("模型没返回内容，检查模型名是否可用")
            return sb.toString()
        } finally {
            conn.disconnect()
        }
    }

    /** 非流式兜底：有些中转只吃 stream=false。 */
    fun chatOnce(cfg: Cfg, prompt: String): String {
        if (cfg.key.isBlank()) throw IllegalStateException("还没填 API Key")
        val base = cfg.base.trim().ifEmpty { DEFAULT_BASE }.trimEnd('/')
        val url = URL("$base/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 180000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer ${cfg.key.trim()}")
        }
        val body = JSONObject().apply {
            put("model", cfg.model.trim().ifEmpty { DEFAULT_MODEL })
            put("stream", false)
            put("temperature", 0.2)
            put("max_tokens", 2048)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", cfg.system))
                put(JSONObject().put("role", "user").put("content", prompt))
            })
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code ${text.take(400)}")
            val o = JSONObject(text)
            val msg = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            val c = msg?.optString("content", "") ?: ""
            if (c.isEmpty()) throw IllegalStateException("模型没返回内容：${text.take(300)}")
            return c
        } finally {
            conn.disconnect()
        }
    }

    /** 诊断用的提示词：把设备事实、分析结论、构建日志、运行时证据拼成一份材料。 */
    fun diagnosePrompt(material: String): String = buildString {
        append("下面是我这台机器的超频现场数据，帮我判断：\n")
        append("1) 当前这档能不能稳住，瓶颈在带宽还是面板本身；\n")
        append("2) 有没有踩到“改了 clock 但白名单没通”这类致命问题；\n")
        append("3) 给出一个具体建议档位和对应的 clock 数值（htotal*vtotal*fps/1000，单位 kHz），并说清验证命令。\n")
        append("材料：\n")
        append(material)
    }
}
