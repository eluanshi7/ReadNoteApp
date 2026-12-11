package com.readnote.app.ai

import android.content.Context
import com.readnote.app.data.FetchedArticle
import com.readnote.app.data.Settings.apiBaseUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

class LlmClient(
    private val context: Context?,
    private val apiKey: String,
    private val model: String,
    /** 推理档位：low / medium / high，对 kimi-k3 与 deepseek 系列生效。 */
    private val effort: String = "low",
    baseUrl: String? = null,
) {

    private val endpoint: String =
        (baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: context?.apiBaseUrl
            ?: DEFAULT_BASE_URL)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(240, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 验证 API Key 是否可用（列出模型，轻量调用）。 */
    suspend fun testConnection(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$endpoint/models")
                .header("Authorization", "Bearer $apiKey")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 401) throw AiAuthException("API Key 无效，请检查")
                if (!resp.isSuccessful) throw AiException("连接失败（HTTP ${resp.code}）")
                val body = JSONObject(resp.body!!.string())
                body.getJSONArray("data").length()
            }
        }
    }

    /** 把文章全文整理成结构化 HTML 阅读笔记，并自动判断分类与标签。 */
    suspend fun summarize(
        article: FetchedArticle,
        existingCategories: List<String>,
        eli5: Boolean = false,
        diagram: Boolean = false,
    ): AiNoteResult =
        withContext(Dispatchers.IO) {
            var text = article.plainText.replace(Regex("\\s+"), " ").trim()
            if (text.length < 100) throw AiPermanentException("正文太短，无法整理")

            if (text.length > MAX_INPUT_CHARS) {
                text = text.take(18000) +
                    "\n……（中间内容过长已省略）……\n" +
                    text.takeLast(6000)
            }

            val categoryHint = if (existingCategories.isEmpty()) "（知识库暂无分类）"
            else existingCategories.joinToString("、")

            val userContent = buildString {
                append("文章标题：").append(article.title).append('\n')
                if (article.account.isNotBlank()) append("来源：").append(article.account).append('\n')
                append("知识库现有分类：").append(categoryHint).append('\n')
                append('\n').append(text)
            }

            val raw = chat(buildSystemPrompt(eli5, diagram), userContent)
            var cleaned = cleanModelOutput(raw)

            // 解析末尾的分类标记：<!--CLASSIFY:{"category":"...","tags":["..."]}-->
            var category: String? = null
            var tags: List<String> = emptyList()
            val metaMatch = Regex("""<!--CLASSIFY:(\{.*?\})-->""", RegexOption.DOT_MATCHES_ALL)
                .find(cleaned)
            if (metaMatch != null) {
                runCatching {
                    val meta = JSONObject(metaMatch.groupValues[1])
                    category = meta.optString("category").trim().ifBlank { null }
                    tags = meta.optJSONArray("tags")?.let { arr ->
                        (0 until arr.length()).map { arr.getString(it).trim() }
                            .filter { it.isNotEmpty() }.take(6)
                    } ?: emptyList()
                }
                cleaned = cleaned.replace(metaMatch.value, "").trim()
            }
            if (cleaned.length < 50) throw AiException("AI 没有生成有效笔记")
            AiNoteResult(
                html = cleaned,
                plainText = cleaned.replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ").trim(),
                category = category,
                tags = tags,
            )
        }

    /** 只为文章生成一段"白话解读"HTML 片段（<h2>白话解读</h2><p>…</p>），用于给旧笔记补段落。 */
    suspend fun eli5Paragraph(title: String, plainText: String): String =
        withContext(Dispatchers.IO) {
            var text = plainText.replace(Regex("\\s+"), " ").trim()
            if (text.length < 80) throw AiPermanentException("正文太短")
            if (text.length > MAX_INPUT_CHARS) {
                text = text.take(18000) + "\n……（中间内容过长已省略）……\n" + text.takeLast(6000)
            }
            val out = chat(ELI5_PROMPT, "文章标题：$title\n\n$text")
            val cleaned = cleanModelOutput(out)
            if (!cleaned.contains("白话解读")) throw AiException("AI 没有生成有效解读")
            cleaned
        }

    /** 根据本周新笔记的标题与摘要生成阅读周报（HTML 片段）。 */
    suspend fun weeklyReport(weekNotes: List<Pair<String, String>>): String =
        withContext(Dispatchers.IO) {
            val listing = weekNotes.take(60).joinToString("\n\n") { (title, snippet) ->
                "【$title】\n$snippet"
            }
            val prompt = "这是用户本周收藏并整理的 ${weekNotes.size} 篇阅读笔记的标题与摘要：\n\n$listing"
            val raw = chat(WEEKLY_PROMPT, prompt)
            cleanModelOutput(raw)
        }

    // ---------- 内部 ----------

    private suspend fun chat(systemPrompt: String, userContent: String): String {
        val ctx = context
        if (ctx != null) {
            return AiGovernor.withPermit(ctx) {
                try {
                    val (content, usage) = cancellable { calls ->
                        chatStream(calls, systemPrompt, userContent)
                    }
                    AiGovernor.onSuccess(ctx, usage.first, usage.second)
                    content
                } catch (e: AiAuthException) {
                    AiGovernor.onPause(ctx, AiGovernor.Pause.AUTH, e.message.orEmpty())
                    throw e
                } catch (e: AiQuotaException) {
                    AiGovernor.onPause(ctx, AiGovernor.Pause.QUOTA, e.message.orEmpty())
                    throw e
                } catch (e: AiRateLimitException) {
                    AiGovernor.onRateLimit(ctx, e.retryAfterSec)
                    throw e
                }
            }
        }
        return cancellable { calls -> chatStream(calls, systemPrompt, userContent) }.first
    }

    private suspend fun <T> cancellable(block: (MutableList<Call>) -> T): T {
        val calls = Collections.synchronizedList(mutableListOf<Call>())
        val handle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) calls.forEach { it.cancel() }
        }
        try {
            return runInterruptible(Dispatchers.IO) { block(calls) }
        } finally {
            handle.dispose()
        }
    }

    private fun chatStream(
        calls: MutableList<Call>,
        systemPrompt: String,
        userContent: String,
    ): Pair<String, Pair<Long, Long>> {
        val payload = JSONObject().apply {
            put("model", model)
            put("max_tokens", if (effort == "high") 12000 else 8000)
            if (model.startsWith("kimi-k3") || model.startsWith("deepseek")) {
                put("reasoning_effort", effort)
            }
            put("stream", true)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
        }

        val req = Request.Builder()
            .url("$endpoint/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val call = client.newCall(req)
        calls.add(call)
        call.execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty()
                throw classifyError(resp.code, resp.header("Retry-After"), errBody)
            }
            val source = resp.body?.source() ?: throw AiException("AI 返回为空")
            val sb = StringBuilder()
            var finishReason = ""
            var promptTokens = 0L
            var completionTokens = 0L
            var done = false

            while (true) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") {
                    done = true
                    break
                }
                val json = runCatching { JSONObject(data) }.getOrNull() ?: continue
                if (json.optJSONObject("error") != null) {
                    throw classifyError(0, null, json.toString())
                }
                val usage = json.optJSONObject("usage")
                    ?: json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("usage")
                if (usage != null) {
                    promptTokens = usage.optLong("prompt_tokens", promptTokens)
                    completionTokens = usage.optLong("completion_tokens", completionTokens)
                }
                val choice = json.optJSONArray("choices")?.optJSONObject(0)
                if (choice != null) {
                    val delta = choice.optString("content", "")
                    if (delta.isNotEmpty() && delta != "null") sb.append(delta)
                    val fr = choice.optString("finish_reason", "")
                        .takeIf { it.isNotEmpty() && it != "null" }
                    if (fr != null) finishReason = fr
                }
            }

            if (finishReason == "content_filter") throw AiPermanentException("内容被 AI 服务的审核拦截")
            if (finishReason == "length") {
                throw AiPermanentException("AI 输出过长被截断（可在 AI 设置里调低生成档位后手动重试）")
            }
            if (!done && finishReason.isEmpty()) throw AiException("AI 返回中途断开")
            if (sb.isEmpty()) throw AiException("AI 没有返回内容")

            val inTok = promptTokens.takeIf { it > 0 }
                ?: ((systemPrompt.length + userContent.length) / 1.5).toLong()
            val outTok = completionTokens.takeIf { it > 0 } ?: sb.length.toLong()
            return sb.toString() to (inTok to outTok)
        }
    }

    private fun classifyError(code: Int, retryAfter: String?, body: String): AiException {
        val err = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
        val type = err?.optString("type").orEmpty()
        val msg = err?.optString("message").orEmpty()
        val lower = "$type $msg".lowercase(Locale.ROOT)
        return when {
            code == 401 || "invalid_authentication" in lower ->
                AiAuthException("API Key 无效，请在设置中检查")
            listOf("quota", "balance", "余额", "suspended").any { it in lower } ->
                AiQuotaException("AI 余额不足或额度已用完，AI 整理已暂停。充值后在首页菜单点「恢复 AI 队列」")
            code == 429 || "rate_limit" in lower || "overloaded" in lower ->
                AiRateLimitException(retryAfter?.toLongOrNull() ?: 30L, "请求太频繁，稍后自动重试")
            "content_filter" in lower || "high risk" in lower ->
                AiPermanentException("内容被 AI 服务的审核拦截")
            code == 400 || code == 413 || code == 422 ->
                AiPermanentException("请求不被接受（HTTP $code）" + msg.take(60))
            else -> AiException("AI 服务异常（HTTP $code）")
        }
    }

    private fun cleanModelOutput(raw: String): String {
        var s = raw.trim()
        s = s.removePrefix("```html").removePrefix("```HTML").removePrefix("```")
        s = s.removeSuffix("```").trim()
        // 先把 SVG 块抽出保护起来（SVG 的标签和属性必须原样保留），清洗完正文再放回
        val svgs = mutableListOf<String>()
        s = Regex("<svg[\\s\\S]*?</svg>", RegexOption.IGNORE_CASE).replace(s) { m ->
            svgs += sanitizeSvg(m.value)
            "SVGBLOCKPLACEHOLDER${svgs.size - 1}END"
        }
        val allowed = setOf("h2", "h3", "p", "ul", "ol", "li", "blockquote", "strong", "em", "br")
        s = s.replace(Regex("</?([a-zA-Z0-9]+)[^>]*>")) { m ->
            val tag = m.groupValues[1].lowercase()
            if (tag in allowed) {
                if (m.value.startsWith("</")) "</$tag>" else "<$tag>"
            } else ""
        }
        svgs.forEachIndexed { i, svg ->
            s = s.replace("SVGBLOCKPLACEHOLDER${i}END", svg)
        }
        return s
    }

    /** SVG 安全清洗：去掉脚本和事件属性，保留图形元素本身。 */
    private fun sanitizeSvg(svg: String): String {
        var s = svg
        s = s.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\son[a-zA-Z]+\\s*=\\s*(\"[^\"]*\"|'[^']*')"), "")
        return s
    }

    companion object {
        private const val DEFAULT_BASE_URL = "https://api.moonshot.cn/v1"
        private const val MAX_INPUT_CHARS = 24000
        const val PROMPT_VERSION = 1

        private fun buildSystemPrompt(eli5: Boolean, diagram: Boolean): String {
            val eli5Section = if (eli5) """
   <h2>白话解读</h2>：假设读者完全不懂这个领域，用最通俗的大白话（可以打比方、举生活里的例子）把这篇文章最核心的意思讲明白，3-6 句话，不用任何专业术语
""" else ""
            val svgTagNote = if (diagram) "；“一图看懂”部分例外，可使用 <svg> 及其内部元素" else ""
            val diagramSection = if (diagram) """
   <h2>一图看懂</h2>：用一个内联 SVG 简易框图概括这篇文章的核心逻辑。要求：
   - 直接输出 <svg viewBox="0 0 640 高度" xmlns="http://www.w3.org/2000/svg">…</svg>，按 640 宽设计，高度 200-420 之间按内容定
   - 只用 <rect>、<line>、<path>、<polygon>、<circle>、<text> 元素；极简黑白线框风：不要背景色块，方框用 fill="none" stroke="black" stroke-width="1.5" rx="6"，文字用 fill="black" font-size="14" 到 "16"
   - 3-6 个方框节点，每个框内一句话不超过 12 个字；方框之间用带箭头的连线（path + 三角形 polygon）表示逻辑关系或流程走向
   - 所有元素坐标必须在 viewBox 范围内、不重叠不超出；文字水平居中于方框（text-anchor="middle"）
   - 不用彩色填充、滤镜、渐变、外部引用和脚本
""" else ""
            return """你是一位专业的阅读笔记助手。用户会给你一篇网络文章的全文、知识库现有分类列表，请生成一份高质量的结构化阅读笔记并完成归类。

输出要求：
1. 先输出笔记正文，再输出归类标记（见第 6 条），除此之外不要输出任何其他内容
2. 笔记正文是 HTML 片段，不要输出 <html>、<head>、<body> 标签，不要用 Markdown 代码块包裹
3. 正文只能使用这些标签：<h2>、<p>、<ul>、<ol>、<li>、<blockquote>、<strong>、<em>$svgTagNote
4. 篇幅硬性上限：整篇笔记的文字合计不超过 2000 字（不含 HTML 标签、框图代码和归类标记），宁短勿长，写够即止
5. 正文严格按以下结构：
   <h2>摘要</h2>：2-4 句话概括全文核心内容
$eli5Section$diagramSection   <h2>核心要点</h2>：用 <ul> 列出 4-6 条要点，每条不超过 60 字，要点之间不重复
   <h2>金句摘录</h2>：用 <blockquote> 摘录 1-2 句原文中最精彩的话
   <h2>思考与行动</h2>：用 <ul> 列出 2-3 条这篇文章带来的启发或可落地的行动建议，每条不超过 60 字
6. 忠于原文，摘要和要点不得编造原文没有的信息；"思考与行动"可以有自己的发挥；语言简练，去除广告、推广、引导关注等噪声
7. 正文结束后，另起一行输出归类标记，格式严格如下（不要加其他文字）：
   <!--CLASSIFY:{"category":"分类名","tags":["标签1","标签2","标签3"]}-->
   - category：从用户提供的现有分类中选最相近的一个；如果都不相关，给出一个简洁的新分类名（2-8 个字）
   - tags：3-5 个能概括文章主题的关键词，用于跨分类关联检索"""
        }

        private const val ELI5_PROMPT = """用户会给你一篇文章的标题和正文，请写一段"白话解读"。

输出要求：
1. 只输出一个 HTML 片段，格式严格为：<h2>白话解读</h2><p>解读内容</p>
2. 假设读者完全不懂这个领域，用最通俗的大白话把文章最核心的意思讲明白，可以打比方、举生活里的例子，3-6 句话
3. 不用任何专业术语；必须忠于原文，不得编造原文没有的信息
4. 除此之外不要输出任何其他内容，不要用 Markdown 代码块包裹"""

        private const val WEEKLY_PROMPT = """你是一位阅读周报撰写助手。用户会给你他本周收藏的阅读笔记清单（标题+摘要），请写一份本周阅读周报。

输出要求：
1. 直接输出 HTML 片段，不要 <html>、<body> 标签，不要用 Markdown 代码块包裹
2. 只能使用这些标签：<h2>、<h3>、<p>、<ul>、<ol>、<li>、<blockquote>、<strong>、<em>
3. 结构：
   <h2>本周概览</h2>：本周读了多少篇、主要集中在哪些主题，一段话总结
   <h2>主题脉络</h2>：把本周内容归纳成 2-4 条主题线索，每条说明涉及哪些笔记、它们之间的关系
   <h2>重点笔记</h2>：挑出 3-5 篇最值得回味的，每篇一句话点评为什么值得读
   <h2>下周建议</h2>：基于本周阅读脉络，给出 2-3 个值得深入的方向
4. 语气像一位了解读者的老朋友，简洁有洞察，不要流水账"""
    }
}
