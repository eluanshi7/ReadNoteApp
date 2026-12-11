package com.readnote.app.ai

import com.readnote.app.data.FetchedArticle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

open class AiException(message: String) : Exception(message)

/** 限流错误：携带服务端建议的等待秒数（Retry-After）。 */
class AiRateLimitException(val retryAfterSec: Long, message: String) : AiException(message)

data class AiNoteResult(
    val html: String,
    val plainText: String,
    val category: String?,
    val tags: List<String>,
)

class LlmClient(
    private val apiKey: String,
    private val model: String,
    /** 推理档位：low / medium / high，仅 kimi-k3 系列生效。 */
    private val effort: String = "low",
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 验证 API Key 是否可用（列出模型，轻量调用）。 */
    suspend fun testConnection(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/models")
                .header("Authorization", "Bearer $apiKey")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 401) throw AiException("API Key 无效，请检查")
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
            val text = article.plainText.replace(Regex("\\s+"), " ").trim()
            if (text.length < 100) throw AiException("正文太短，无法整理")

            val truncated = if (text.length > MAX_INPUT_CHARS) {
                text.take(MAX_INPUT_CHARS * 3 / 4) +
                    "\n……（中间内容过长已省略）……\n" +
                    text.takeLast(MAX_INPUT_CHARS / 4)
            } else text

            val categoryHint = if (existingCategories.isEmpty()) "（知识库暂无分类）"
            else existingCategories.joinToString("、")

            val userContent = buildString {
                append("文章标题：").append(article.title).append('\n')
                if (article.account.isNotBlank()) append("来源：").append(article.account).append('\n')
                append("知识库现有分类：").append(categoryHint).append('\n')
                append('\n').append(truncated)
            }

            val html = AI_MUTEX.withLock { chat(buildSystemPrompt(eli5, diagram), userContent) }
            val cleaned = cleanModelOutput(html)

            // 解析末尾的分类标记：<!--CLASSIFY:{"category":"...","tags":["..."]}-->
            var category: String? = null
            var tags: List<String> = emptyList()
            var body = cleaned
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
                body = cleaned.replace(metaMatch.value, "").trim()
            }
            if (body.length < 50) throw AiException("AI 没有生成有效笔记")
            AiNoteResult(
                html = body,
                plainText = body.replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ").trim(),
                category = category,
                tags = tags,
            )
        }

    /** 只为文章生成一段"白话解读"HTML 片段（<h2>白话解读</h2><p>…</p>），用于给旧笔记补段落。 */
    suspend fun eli5Paragraph(title: String, plainText: String): String =
        withContext(Dispatchers.IO) {
            val text = plainText.replace(Regex("\\s+"), " ").trim()
            if (text.length < 80) throw AiException("正文太短")
            val truncated = if (text.length > 20000) {
                text.take(15000) + "\n……（中间内容过长已省略）……\n" + text.takeLast(5000)
            } else text
            val out = AI_MUTEX.withLock { chat(ELI5_PROMPT, "文章标题：$title\n\n$truncated") }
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
            val prompt = buildString {
                append("这是用户本周收藏并整理的 ").append(weekNotes.size).append(" 篇阅读笔记的标题与摘要：\n\n")
                append(listing)
            }
            val html = AI_MUTEX.withLock { chat(WEEKLY_PROMPT, prompt) }
            cleanModelOutput(html)
        }

    // ---------- 内部 ----------

    private fun chat(systemPrompt: String, userContent: String): String {
        val payload = JSONObject().apply {
            put("model", model)
            // kimi-k3 系列为推理模型，temperature 只允许 1（即不传）；
            // 推理过程会消耗 token，max_tokens 需要预留充足
            put("max_tokens", 16384)
            // k3 系列支持 reasoning_effort 三档；档位由设置页控制，
            // low 档可省掉绝大部分思考 token，速度快约一倍
            if (model.startsWith("kimi-k3")) put("reasoning_effort", effort)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
        }

        val req = Request.Builder()
            .url("$BASE_URL/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            when {
                resp.code == 401 -> throw AiException("API Key 无效，请在设置中检查")
                resp.code == 429 -> {
                    // 限流：读取服务端建议的等待时间（没有就默认 60 秒）
                    val retryAfter = resp.header("Retry-After")?.toLongOrNull() ?: 60L
                    throw AiRateLimitException(retryAfter, "请求太频繁或额度不足，请稍后再试")
                }
                !resp.isSuccessful -> throw AiException("AI 服务异常（HTTP ${resp.code}）")
            }
            val root = runCatching { JSONObject(body) }.getOrElse { throw AiException("AI 返回格式异常") }
            root.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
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
        private const val BASE_URL = "https://api.moonshot.cn/v1"
        private const val MAX_INPUT_CHARS = 60000

        /** 全局单飞锁：整个 App 任意时刻只允许一个 AI 请求在跑，避免并发触发限流。 */
        private val AI_MUTEX = Mutex()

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
4. 正文严格按以下结构：
   <h2>摘要</h2>：3-5 句话概括全文核心内容
$eli5Section$diagramSection   <h2>核心要点</h2>：用 <ul> 列出 5-8 条要点，每条一两句话，要点之间不重复
   <h2>金句摘录</h2>：用 <blockquote> 摘录 1-3 句原文中最精彩的话
   <h2>思考与行动</h2>：用 <ul> 列出 2-3 条这篇文章带来的启发或可落地的行动建议
5. 忠于原文，摘要和要点不得编造原文没有的信息；"思考与行动"可以有自己的发挥；语言简练，去除广告、推广、引导关注等噪声
6. 正文结束后，另起一行输出归类标记，格式严格如下（不要加其他文字）：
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
