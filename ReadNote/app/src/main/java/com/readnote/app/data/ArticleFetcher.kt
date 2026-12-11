package com.readnote.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class FetchException(message: String) : Exception(message)

class ArticleFetcher {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun fetch(url: String): FetchedArticle = withContext(Dispatchers.IO) {
        val html = httpGet(url, referer = null)
            ?: throw FetchException("无法打开文章页面，请检查网络")
        if (html.length < 500) throw FetchException("页面内容异常，文章可能已被删除")

        val doc = Jsoup.parse(html, url)
        val isWeChat = url.contains("weixin.qq.com") || doc.selectFirst("#js_content") != null
        val article = if (isWeChat) parseWeChat(doc, url, html) else parseGeneric(doc, url)
        article
    }

    suspend fun downloadImage(url: String, referer: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            httpGetBytes(url, referer)
        } catch (e: Exception) {
            null
        }
    }

    // ---------- 微信公众号解析 ----------

    private fun parseWeChat(doc: Document, url: String, rawHtml: String): FetchedArticle {
        // 先识别特殊页面，给出准确原因
        when {
            rawHtml.contains("该内容已被发布者删除") || rawHtml.contains("此内容因违规无法查看") ->
                throw FetchException("文章已被发布者删除或因违规无法查看")
            rawHtml.contains("环境异常") || rawHtml.contains("完成验证") ||
                rawHtml.contains("操作频繁") ->
                throw FetchException("微信触发了访问验证，请稍后再重新分享")
        }

        val title = doc.selectFirst("#activity-name")?.text()?.trim().orEmpty()
            .ifBlank { doc.selectFirst("h1.rich_media_title")?.text()?.trim().orEmpty() }
            .ifBlank { doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim().orEmpty() }
            .ifBlank { doc.selectFirst("meta[name=twitter:title]")?.attr("content")?.trim().orEmpty() }
            .ifBlank { extractJsVar(rawHtml, "msg_title") }
            .ifBlank { doc.title().trim() }
            .ifBlank { throw FetchException("没有识别到文章标题（可能不是文章页，如图片消息/视频号）") }

        val account = doc.selectFirst("#js_name")?.text()?.trim().orEmpty()
            .ifBlank { extractJsVar(rawHtml, "nickname") }

        val publishTime = run {
            val m = Regex("""var\s+ct\s*=\s*"(\d{9,})"""").find(rawHtml)
            val epoch = m?.groupValues?.get(1)?.toLongOrNull()
            if (epoch != null) {
                DateTimeFormatter.ofPattern("yyyy-MM-dd")
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.ofEpochSecond(epoch))
            } else {
                Regex("""var\s+createTime\s*=\s*'([^']+)'""").find(rawHtml)
                    ?.groupValues?.get(1)?.take(10).orEmpty()
            }
        }

        val content = doc.selectFirst("#js_content")
            ?: throw FetchException("没有识别到正文内容，可能不是有效的公众号文章")

        cleanContent(content)
        val images = rewriteImages(content)

        return FetchedArticle(
            url = url,
            title = title,
            account = account,
            publishTime = publishTime,
            contentHtml = content.html(),
            plainText = content.text(),
            images = images,
        )
    }

    // ---------- 通用网页解析（非微信链接的兜底） ----------

    private fun parseGeneric(doc: Document, url: String): FetchedArticle {
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim().orEmpty()
            .ifBlank { doc.title().trim() }
            .ifBlank { throw FetchException("没有识别到文章标题") }

        val content = doc.selectFirst("article")
            ?: doc.selectFirst("main")
            ?: doc.body()
            ?: throw FetchException("没有识别到正文内容")

        // 选一个文本量最大的容器，尽量逼近正文
        var best: Element = content
        var bestLen = content.text().length
        content.select("div, section").forEach { el ->
            val len = el.text().length
            if (len > bestLen * 6 / 10 && el.select("div, section").size < 40 && len > 200) {
                if (len > bestLen || best === content) {
                    best = el
                    bestLen = len
                }
            }
        }

        cleanContent(best)
        val images = rewriteImages(best)

        return FetchedArticle(
            url = url,
            title = title,
            account = doc.selectFirst("meta[property=og:site_name]")?.attr("content")?.trim().orEmpty(),
            publishTime = "",
            contentHtml = best.html(),
            plainText = best.text(),
            images = images,
        )
    }

    // ---------- 清洗与图片重写 ----------

    private fun cleanContent(content: Element) {
        content.select("script, style, link[rel=stylesheet], iframe").remove()
        content.attr("style", "") // 公众号正文容器默认 visibility:hidden
        content.select("[style*=visibility]").forEach { el ->
            el.attr("style", el.attr("style").replace(Regex("visibility\\s*:\\s*hidden;?"), ""))
        }
    }

    private fun rewriteImages(content: Element): List<FetchedImage> {
        val result = mutableListOf<FetchedImage>()
        val imgs = content.select("img")
        imgs.forEachIndexed { index, img ->
            val remote = img.attr("data-src").trim().ifBlank { img.attr("src").trim() }
            if (remote.startsWith("http") && result.size < MAX_IMAGES) {
                val ext = imageExt(remote)
                val local = "img_${index}.$ext"
                result += FetchedImage(remoteUrl = remote, localName = local)
                img.attr("src", local)
            }
            // 清理微信的懒加载属性，避免阅读页显示异常
            listOf("data-src", "data-w", "data-ratio", "data-type", "data-s",
                "data-croporisrc", "data-cropx1", "data-cropx2", "data-cropy1", "data-cropy2",
                "data-backw", "data-backh", "data-imgfileid", "srcset"
            ).forEach { img.removeAttr(it) }
            img.attr("loading", "lazy")
            img.attr("style", "max-width:100%;height:auto;")
        }
        return result
    }

    private fun imageExt(url: String): String {
        val fmt = Regex("""wx_fmt=([a-zA-Z]+)""").find(url)?.groupValues?.get(1)?.lowercase()
        return when (fmt) {
            "jpeg", "jpg" -> "jpg"
            "png", "gif", "webp", "bmp", "svg" -> fmt
            else -> "jpg"
        }
    }

    /** 从微信页面的 JS 变量中提取值（var msg_title = '...'），处理 HTML 实体。 */
    private fun extractJsVar(rawHtml: String, name: String): String {
        val v = Regex("""var\s+$name\s*=\s*['"]([^'"]*)['"]""")
            .find(rawHtml)?.groupValues?.get(1)?.trim().orEmpty()
        if (v.isEmpty()) return ""
        return v
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    // ---------- HTTP ----------

    private fun httpGet(url: String, referer: String?): String? =
        httpGetBytes(url, referer)?.toString(Charsets.UTF_8)

    private fun httpGetBytes(url: String, referer: String?): ByteArray? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", WECHAT_UA)
            .header("Accept", "text/html,application/xhtml+xml,image/avif,image/webp,image/*,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .apply { referer?.let { header("Referer", it) } }
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.bytes() else null
            }
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val MAX_IMAGES = 120
        private const val WECHAT_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.47"

        fun extractUrl(text: String?): String? {
            if (text.isNullOrBlank()) return null
            val urls = Regex("""https?://[^\s"')\]]+""").findAll(text).map { it.value }.toList()
            if (urls.isEmpty()) return null
            return urls.firstOrNull { it.contains("weixin.qq.com") } ?: urls.first()
        }
    }
}
