package com.readnote.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class NoteStore(context: Context) {

    val rootDir: File = File(context.filesDir, "notes")
    private val indexFile: File get() = File(rootDir, "index.json")

    init {
        // 启动时自愈：索引损坏/丢失但笔记目录还在时，从每篇 note.html 重建索引
        repairIndexIfNeeded()
    }

    /**
     * 索引损坏自愈。索引文件损坏、缺失或为空，而笔记目录里还有 note.html 时，
     * 从每篇笔记的 HTML 中提取标题/分类/标签/原文链接等信息重建索引，
     * 避免用户误看到空库；本方法只在异常状态下执行一次完整扫描。
     */
    @Synchronized
    private fun repairIndexIfNeeded() {
        val parsed = indexFile.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
        }?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
        val indexHealthy = parsed != null && (parsed.optJSONArray("notes")?.length() ?: 0) > 0
        if (indexHealthy) return
        val dirs = rootDir.listFiles { f -> f.isDirectory && File(f, "note.html").isFile }
            ?.sortedBy { it.lastModified() } ?: return
        if (dirs.isEmpty()) return

        val categories = mutableListOf(DEFAULT_CATEGORY)
        val notes = mutableListOf<Note>()
        for (d in dirs) {
            val raw = runCatching { File(d, "note.html").readText(Charsets.UTF_8) }.getOrNull()
                ?: continue
            val info = parseNoteHtml(raw)
            val imgs = d.listFiles { f ->
                f.isFile && f.extension.lowercase() in IMG_EXTS && f.name != "thumb_dl.img"
            }.orEmpty()
            val now = System.currentTimeMillis()
            val note = Note(
                id = d.name,
                title = info.title.ifEmpty { "(未命名)" },
                account = info.account,
                url = info.url,
                publishTime = info.publishTime,
                savedAt = d.lastModified().coerceAtLeast(0),
                category = info.category.ifEmpty { DEFAULT_CATEGORY },
                snippet = readSnippet(d, raw),
                imageCount = imgs.size,
                tags = info.tags,
                aiProcessed = info.aiProcessed,
                updatedAt = now,
            )
            note.thumb = imgs.firstOrNull()?.name ?: ""
            notes += note
            if (note.category !in categories) categories += note.category
        }
        if (notes.isNotEmpty()) saveIndex(categories, notes)
    }

    private data class ParsedNote(
        val title: String,
        val account: String,
        val publishTime: String,
        val category: String,
        val tags: List<String>,
        val url: String,
        val aiProcessed: Boolean,
    )

    private fun stripTags(s: String): String =
        s.replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** 从 note.html 中提取元数据；模板见 HtmlTemplate，导入的整页 HTML 也能提取标题。 */
    private fun parseNoteHtml(raw: String): ParsedNote {
        fun pick(pattern: String): String? =
            Regex(pattern, RegexOption.DOT_MATCHES_ALL).find(raw)?.groupValues?.get(1)

        var title = pick("""<h1 class="note-title">(.*?)</h1>""")?.let(::stripTags).orEmpty()
        if (title.isEmpty()) {
            title = pick("""<title>(.*?)</title>""")?.let(::stripTags).orEmpty()
        }
        var account = ""
        var publishTime = ""
        var category = ""
        pick("""<div class="note-meta">(.*?)</div>""")?.let { meta ->
            for (p in meta.split(" · ")) {
                val part = stripTags(p)
                when {
                    part.startsWith("分类：") -> category = part.removePrefix("分类：").trim()
                    part.any { it.isDigit() } && publishTime.isEmpty() -> publishTime = part
                    account.isEmpty() -> account = part
                }
            }
        }
        val tags = pick("""<div class="note-tags">(.*?)</div>""")?.let { line ->
            Regex("""<span>#?(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(line).map { stripTags(it.groupValues[1]) }
                .filter { it.isNotEmpty() }.toList()
        }.orEmpty()
        val url = pick("""<div class="note-source"><a href="(.*?)">""") ?: ""
        val hasWarning = raw.contains("""<div class="ai-warning">""")
        val looksAi = raw.contains("<h2>摘要</h2>") && raw.contains("<h2>核心要点</h2>")
        return ParsedNote(title, account, publishTime, category, tags, url,
            aiProcessed = !hasWarning && looksAi)
    }

    private fun readSnippet(dir: File, raw: String): String {
        val txt = File(dir, "content.txt")
        if (txt.isFile) {
            val text = runCatching { txt.readText(Charsets.UTF_8) }
                .getOrNull()?.replace(Regex("\\s+"), " ")?.trim()
            if (!text.isNullOrEmpty()) return text.take(SNIPPET_LENGTH)
        }
        val body = Regex("""<article class="note-content">(.*?)</article>""", RegexOption.DOT_MATCHES_ALL)
            .find(raw)?.groupValues?.get(1)
        return body?.let(::stripTags)?.take(SNIPPET_LENGTH) ?: ""
    }

    companion object {
        const val DEFAULT_CATEGORY = "默认"
        const val NAV_CATEGORY = "导航目录"
        const val NAV_NOTE_ID = "nav-index"
        const val WEEKLY_CATEGORY = "阅读周报"

        /** 占位笔记处理阶段（Note.pending）。 */
        const val STAGE_FETCH = 1
        const val STAGE_AI = 2
        /** 排队中：已入队但未开始抓取（严格串行，只有轮到它才发起请求）。 */
        const val STAGE_QUEUED = 3
        const val PENDING_TITLE = "正在整理…"
        const val FAILED_TITLE = "抓取失败"
        private const val SNIPPET_LENGTH = 120
        private val IMG_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif")
        private val INDEX_LOCK = ReentrantLock()

        private val IMG_SRC_REGEX = Regex("<img[^>]+(?:src|data-src)=\"([^\"]+)\"")

        /** 从 HTML 中提取第一张图片的地址（src 或微信的 data-src）。 */
        fun extractFirstImage(html: String): String? =
            IMG_SRC_REGEX.find(html)?.groupValues?.get(1)

        private val WECHAT_URL_REGEX =
            Regex("https?://mp\\.weixin\\.qq\\.com/[^\\s\"'<>）)]+")

        /** 从文本中提取微信公众号原文链接（老笔记补全缩略图用）。 */
        fun extractWechatUrl(text: String): String? =
            WECHAT_URL_REGEX.find(text)?.value
                ?.trimEnd('.', ',', '。', '，', ';', '；')
    }

    // ---------- 索引读写 ----------

    @Synchronized
    private fun loadIndex(): Pair<MutableList<String>, MutableList<Note>> {
        val categories = mutableListOf(DEFAULT_CATEGORY)
        val notes = mutableListOf<Note>()
        val text = indexFile.takeIf { it.isFile() }?.let { f ->
            runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
        } ?: return categories to notes
        // 主索引损坏时尝试用最近的备份恢复，避免误显示为空库
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: runCatching { JSONObject(File(rootDir, "index.json.bak").readText(Charsets.UTF_8)) }.getOrNull()
            ?: return categories to notes
        try {
            val cats = root.optJSONArray("categories") ?: JSONArray()
            for (i in 0 until cats.length()) {
                val c = cats.getString(i).trim()
                if (c.isNotEmpty() && c !in categories) categories += c
            }
            val arr = root.optJSONArray("notes") ?: JSONArray()
            for (i in 0 until arr.length()) {
                runCatching { notes += Note.fromJson(arr.getJSONObject(i)) }
            }
        } catch (_: Exception) {
            // 解析失败时从空开始，文件仍在磁盘上
        }
        return categories to notes
    }

    @Synchronized
    private fun saveIndex(categories: List<String>, notes: List<Note>) {
        rootDir.mkdirs()
        val root = JSONObject()
        root.put("version", 1)
        root.put("categories", JSONArray(categories))
        root.put("notes", JSONArray().apply { notes.forEach { put(it.toJson()) } })
        // 先备份旧索引，再临时文件原子替换，避免写入中途被杀导致索引损坏
        if (indexFile.isFile) {
            runCatching { indexFile.copyTo(File(rootDir, "index.json.bak"), overwrite = true) }
        }
        val tmp = File(rootDir, "index.json.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            indexFile.delete()
            tmp.renameTo(indexFile)
        }
    }

    // ---------- 查询 ----------

    fun categories(): List<String> {
        val cats = loadIndex().first.toMutableList()
        // 导航目录始终排在最前
        if (cats.remove(NAV_CATEGORY)) cats.add(0, NAV_CATEGORY)
        return cats
    }

    fun categoryCounts(): Map<String, Int> {
        val (_, notes) = loadIndex()
        return notes.groupingBy { it.category }.eachCount()
    }

    fun all(): List<Note> = loadIndex().second
        .sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.savedAt })

    fun get(id: String): Note? = loadIndex().second.firstOrNull { it.id == id }

    fun noteDir(note: Note): File = File(rootDir, note.id)

    /**
     * 检索笔记。
     * @param exact true=精确匹配（整个短语连续出现）；false=模糊匹配（空格分词，全部命中即可）
     */
    suspend fun search(query: String, category: String?, exact: Boolean = true): List<Note> =
        withContext(Dispatchers.IO) {
            val q = query.trim().lowercase()
            val base = all().filter { category == null || it.category == category }
            if (q.isEmpty()) return@withContext base

            val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
            base.filter { note ->
                val haystack = buildString {
                    append(note.title.lowercase()).append('\n')
                    append(note.account.lowercase()).append('\n')
                    append(note.snippet.lowercase()).append('\n')
                    append(note.category.lowercase()).append('\n')
                    append(note.tags.joinToString(" ").lowercase()).append('\n')
                    append(fullText(note).lowercase())
                }
                if (exact) haystack.contains(q)
                else tokens.all { haystack.contains(it) }
            }
        }

    private val textCache = HashMap<String, String>()

    @Synchronized
    private fun fullText(note: Note): String {
        textCache[note.id]?.let { return it }
        val f = File(noteDir(note), "content.txt")
        val text = if (f.isFile) runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("") else ""
        if (textCache.size > 200) textCache.clear()
        textCache[note.id] = text
        return text
    }

    // ---------- 保存 ----------

    private data class Materialized(
        val contentHtml: String,
        val savedImages: Int,
        val thumb: String,
        val thumbUrl: String,
    )

    /** 处理正文与图片：原文路径下载全部图片；AI 路径仅抓首图做缩略图。 */
    private suspend fun materialize(
        dir: File,
        article: FetchedArticle,
        overrideContentHtml: String?,
    ): Materialized {
        if (overrideContentHtml != null) {
            var thumb = ""
            var thumbUrl = ""
            val firstImg = article.images.firstOrNull()
            if (firstImg != null) {
                val bytes = ArticleFetcher().downloadImage(firstImg.remoteUrl, article.url)
                if (bytes != null && bytes.size > 200) {
                    File(dir, firstImg.localName).writeBytes(bytes)
                    thumb = firstImg.localName
                } else {
                    thumbUrl = firstImg.remoteUrl
                }
            }
            return Materialized(overrideContentHtml, 0, thumb, thumbUrl)
        }
        // 下载图片；失败的图片回退为远程地址
        val fetcher = ArticleFetcher()
        var contentHtml = article.contentHtml
        var savedImages = 0
        var thumb = ""
        article.images.forEach { img ->
            val bytes = fetcher.downloadImage(img.remoteUrl, article.url)
            if (bytes != null && bytes.size > 200) {
                File(dir, img.localName).writeBytes(bytes)
                savedImages++
                if (thumb.isEmpty()) thumb = img.localName
            } else {
                contentHtml = contentHtml.replace(
                    "src=\"${img.localName}\"", "src=\"${img.remoteUrl}\""
                )
            }
        }
        return Materialized(contentHtml, savedImages, thumb, "")
    }

    private fun bannerHtmlOf(warningBanner: String?): String =
        if (warningBanner.isNullOrBlank()) "" else {
            val esc = warningBanner
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            "<div class=\"ai-warning\">$esc</div>"
        }

    /**
     * 保存笔记。默认保存原文全文（含图片下载）；
     * 传入 [overrideContentHtml] 时保存 AI 整理后的内容，跳过图片下载。
     */
    suspend fun saveArticle(
        article: FetchedArticle,
        category: String,
        overrideContentHtml: String? = null,
        overridePlainText: String? = null,
        warningBanner: String? = null,
        suggestedCategory: String? = null,
        tags: List<String> = emptyList(),
    ): Note =
        withContext(Dispatchers.IO) {
            val id = UUID.randomUUID().toString().replace("-", "").take(12)
            val dir = File(rootDir, id)
            dir.mkdirs()

            val m = materialize(dir, article, overrideContentHtml)

            INDEX_LOCK.withLock {
                val (categories, notes) = loadIndex()
                val plainForSnippet = (overridePlainText ?: article.plainText)
                    .replace(Regex("\\s+"), " ")

                // AI 建议的分类优先；不存在则自动创建
                val finalCategory = suggestedCategory?.trim()
                    ?.takeIf { it.isNotEmpty() && it.length <= 20 }
                    ?: category
                if (finalCategory !in categories) categories += finalCategory

                val note = Note(
                    id = id,
                    title = article.title,
                    account = article.account,
                    url = article.url,
                    publishTime = article.publishTime,
                    savedAt = System.currentTimeMillis(),
                    category = finalCategory,
                    snippet = plainForSnippet.take(SNIPPET_LENGTH),
                    imageCount = m.savedImages,
                    tags = tags,
                    thumb = m.thumb,
                    thumbUrl = m.thumbUrl,
                    aiProcessed = overrideContentHtml != null,
                    updatedAt = System.currentTimeMillis(),
                )

                val html = HtmlTemplate.render(
                    title = note.title,
                    account = note.account,
                    publishTime = note.publishTime,
                    sourceUrl = note.url,
                    category = note.category,
                    tags = note.tags,
                    contentHtml = bannerHtmlOf(warningBanner) + m.contentHtml,
                )
                File(dir, "note.html").writeText(html, Charsets.UTF_8)
                // content.txt 保留原文全文用于搜索（界面不展示）
                File(dir, "content.txt").writeText(article.plainText, Charsets.UTF_8)

                notes.add(0, note)
                saveIndex(categories, notes)
                note
            }
        }

    // ---------- 占位笔记（分享队列） ----------

    /** 创建占位笔记：分享后立即出现在列表里，显示处理进度。 */
    suspend fun createPlaceholder(url: String): Note = withContext(Dispatchers.IO) {
        val (categories, notes) = loadIndex()
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val dir = File(rootDir, id)
        dir.mkdirs()

        val note = Note(
            id = id,
            title = PENDING_TITLE,
            account = "",
            url = url,
            publishTime = "",
            savedAt = System.currentTimeMillis(),
            category = DEFAULT_CATEGORY,
            snippet = url,
            imageCount = 0,
            pending = STAGE_QUEUED,
            updatedAt = System.currentTimeMillis(),
        )
        val html = HtmlTemplate.render(
            title = note.title,
            account = "",
            publishTime = "",
            sourceUrl = url,
            category = note.category,
            contentHtml = "<p>这篇文章正在排队整理中，完成后会自动替换为阅读笔记。</p>",
        )
        File(dir, "note.html").writeText(html, Charsets.UTF_8)
        File(dir, "content.txt").writeText("", Charsets.UTF_8)

        notes.add(0, note)
        saveIndex(categories, notes)
        note
    }

    /** 更新占位笔记的处理阶段（抓取中 / AI 整理中）。 */
    @Synchronized
    fun updatePending(id: String, stage: Int): Boolean {
        val (categories, notes) = loadIndex()
        val note = notes.firstOrNull { it.id == id } ?: return false
        note.pending = stage
        note.updatedAt = System.currentTimeMillis()
        saveIndex(categories, notes)
        return true
    }

    /** 取队列中最早的待处理占位笔记（分享队列的下一个任务）。 */
    fun nextPendingPlaceholder(): Note? = loadIndex().second
        .filter { it.pending > 0 }
        .minByOrNull { it.savedAt }

    /** 占位完成：用抓取/AI 结果替换占位笔记的内容与元数据。 */
    suspend fun completePlaceholder(
        id: String,
        article: FetchedArticle,
        overrideContentHtml: String? = null,
        overridePlainText: String? = null,
        warningBanner: String? = null,
        suggestedCategory: String? = null,
        tags: List<String> = emptyList(),
    ): Boolean = withContext(Dispatchers.IO) {
        if (get(id) == null) return@withContext false
        val dir = File(rootDir, id)
        val m = materialize(dir, article, overrideContentHtml)

        INDEX_LOCK.withLock {
            val (categories, notes) = loadIndex()
            val note = notes.firstOrNull { it.id == id } ?: return@withLock false
            val finalCategory = suggestedCategory?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 20 }
                ?: note.category
            if (finalCategory !in categories) categories += finalCategory

            note.title = article.title
            note.account = article.account
            note.publishTime = article.publishTime
            note.category = finalCategory
            note.snippet = (overridePlainText ?: article.plainText)
                .replace(Regex("\\s+"), " ").take(SNIPPET_LENGTH)
            note.imageCount = m.savedImages
            note.tags = tags
            note.thumb = m.thumb
            note.thumbUrl = m.thumbUrl
            note.aiProcessed = overrideContentHtml != null
            note.pending = 0
            note.updatedAt = System.currentTimeMillis()

            val html = HtmlTemplate.render(
                title = note.title,
                account = note.account,
                publishTime = note.publishTime,
                sourceUrl = note.url,
                category = note.category,
                tags = note.tags,
                contentHtml = bannerHtmlOf(warningBanner) + m.contentHtml,
            )
            File(dir, "note.html").writeText(html, Charsets.UTF_8)
            File(dir, "content.txt").writeText(article.plainText, Charsets.UTF_8)

            saveIndex(categories, notes)
            true
        }
    }

    /** 占位失败：保留占位并标明失败原因（用户可删除后重试）。 */
    suspend fun failPlaceholder(id: String, message: String): Boolean =
        withContext(Dispatchers.IO) {
            val (categories, notes) = loadIndex()
            val note = notes.firstOrNull { it.id == id } ?: return@withContext false
            note.title = FAILED_TITLE
            note.pending = 0
            note.updatedAt = System.currentTimeMillis()
            val html = HtmlTemplate.render(
                title = note.title,
                account = "",
                publishTime = "",
                sourceUrl = note.url,
                category = note.category,
                contentHtml = bannerHtmlOf("抓取失败：$message") +
                    "<p>可删除本条后重新分享原文链接。</p>",
            )
            File(noteDir(note), "note.html").writeText(html, Charsets.UTF_8)
            saveIndex(categories, notes)
            true
        }

    /** 导入用：直接写入一条笔记。fullPageHtml 为完整 HTML 页面时原样保存，否则用模板包装 contentFragment。 */
    suspend fun saveRawNote(
        title: String,
        account: String,
        url: String,
        publishTime: String,
        savedAt: Long,
        category: String,
        fullPageHtml: String?,
        contentFragment: String?,
        plainText: String,
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        fixedId: String? = null,
    ): Note = withContext(Dispatchers.IO) {
        val (categories, notes) = loadIndex()
        val cat = category.trim().ifBlank { DEFAULT_CATEGORY }
        if (cat !in categories) categories += cat

        val id = fixedId ?: UUID.randomUUID().toString().replace("-", "").take(12)
        // 固定 ID：替换旧版本（如每周更新的导航目录）
        if (fixedId != null) {
            notes.removeAll { it.id == fixedId }
            File(rootDir, fixedId).deleteRecursively()
        }
        val dir = File(rootDir, id)
        dir.mkdirs()

        // 缩略图：取内容中第一张图；远程图仅记录地址，列表显示时懒加载
        var thumb = ""
        var thumbUrl = ""
        val imgSrc = extractFirstImage(fullPageHtml ?: contentFragment.orEmpty())
        if (imgSrc != null) {
            if (imgSrc.startsWith("http")) thumbUrl = imgSrc
            else thumb = imgSrc
        }

        val note = Note(
            id = id,
            title = title,
            account = account,
            url = url,
            publishTime = publishTime,
            savedAt = if (savedAt > 0) savedAt else System.currentTimeMillis(),
            category = cat,
            snippet = plainText.replace(Regex("\\s+"), " ").take(SNIPPET_LENGTH),
            imageCount = 0,
            tags = tags,
            pinned = pinned,
            thumb = thumb,
            thumbUrl = thumbUrl,
            updatedAt = System.currentTimeMillis(),
        )

        val html = fullPageHtml ?: HtmlTemplate.render(
            title = note.title,
            account = note.account,
            publishTime = note.publishTime,
            sourceUrl = note.url,
            category = note.category,
            tags = note.tags,
            contentHtml = contentFragment.orEmpty(),
        )
        File(dir, "note.html").writeText(html, Charsets.UTF_8)
        File(dir, "content.txt").writeText(plainText, Charsets.UTF_8)

        notes.add(0, note)
        saveIndex(categories, notes)
        note
    }

    /** 按规范化后的链接查找已有笔记（忽略 utm 等追踪参数；微信链接保留 __biz/mid/idx/sn）。 */
    fun findByUrl(url: String): Note? {
        val target = canonicalUrl(url)
        return loadIndex().second.firstOrNull {
            it.title != FAILED_TITLE && it.url.isNotBlank() && canonicalUrl(it.url) == target
        }
    }

    private fun canonicalUrl(raw: String): String {
        val uri = runCatching { android.net.Uri.parse(raw.trim()) }.getOrNull()
            ?: return raw.trim()
        val host = uri.host.orEmpty().lowercase().removePrefix("www.")
        val path = uri.path.orEmpty().trimEnd('/')
        val wechatKeys = listOf("__biz", "mid", "idx", "sn")
        val params = if (host == "mp.weixin.qq.com" && wechatKeys.any { uri.getQueryParameter(it) != null }) {
            wechatKeys
        } else {
            uri.queryParameterNames.filter { it !in setOf("from", "scene", "spm", "share_token", "chksm") }.sorted()
        }
        val query = params.mapNotNull { k -> uri.getQueryParameter(k)?.let { "$k=$it" } }.joinToString("&")
        return "$host$path?$query"
    }

    /** 按标题+原文链接查重，避免重复导入。 */
    fun existsByTitleAndUrl(title: String, url: String): Boolean {
        val (_, notes) = loadIndex()
        return notes.any { it.title == title && (url.isBlank() || it.url == url) }
    }

    // ---------- 分类管理 ----------

    @Synchronized
    fun addCategory(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val (categories, notes) = loadIndex()
        if (trimmed in categories) return false
        categories += trimmed
        saveIndex(categories, notes)
        return true
    }

    @Synchronized
    fun renameCategory(old: String, new: String): Boolean {
        val trimmed = new.trim()
        if (trimmed.isEmpty() || old == DEFAULT_CATEGORY) return false
        val (categories, notes) = loadIndex()
        if (trimmed in categories || old !in categories) return false
        categories[categories.indexOf(old)] = trimmed
        val now = System.currentTimeMillis()
        notes.forEach {
            if (it.category == old) {
                it.category = trimmed
                it.updatedAt = now
            }
        }
        saveIndex(categories, notes)
        return true
    }

    @Synchronized
    fun deleteCategory(name: String): Boolean {
        if (name == DEFAULT_CATEGORY) return false
        val (categories, notes) = loadIndex()
        if (!categories.remove(name)) return false
        val now = System.currentTimeMillis()
        notes.forEach {
            if (it.category == name) {
                it.category = DEFAULT_CATEGORY
                it.updatedAt = now
            }
        }
        saveIndex(categories, notes)
        return true
    }

    // ---------- 笔记管理 ----------

    @Synchronized
    fun moveNote(id: String, category: String): Boolean {
        val (categories, notes) = loadIndex()
        val note = notes.firstOrNull { it.id == id } ?: return false
        if (category !in categories) return false
        note.category = category
        note.updatedAt = System.currentTimeMillis()
        saveIndex(categories, notes)
        return true
    }

    @Synchronized
    fun deleteNote(id: String): Boolean {
        val (categories, notes) = loadIndex()
        val removed = notes.removeAll { it.id == id }
        if (!removed) return false
        File(rootDir, id).deleteRecursively()
        textCache.remove(id)
        saveIndex(categories, notes)
        return true
    }

    // ---------- 目录页拖拽排序 ----------

    /**
     * 用 AI 整理结果替换一篇「原文」笔记：重渲 note.html，更新摘要/标签/分类，
     * 并标记为已 AI 整理。原文全文（content.txt）保留用于搜索。
     */
    suspend fun applyAiRewrite(
        id: String,
        aiHtml: String,
        aiPlainText: String,
        suggestedCategory: String?,
        tags: List<String>,
        aiSig: String = "",
    ): Boolean = withContext(Dispatchers.IO) {
        INDEX_LOCK.withLock {
            val (categories, notes) = loadIndex()
            val note = notes.firstOrNull { it.id == id } ?: return@withLock false

            note.aiSig = aiSig
            val finalCat = suggestedCategory?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 20 }
            if (finalCat != null) {
                if (finalCat !in categories) categories += finalCat
                note.category = finalCat
            }
            note.snippet = aiPlainText.replace(Regex("\\s+"), " ").take(SNIPPET_LENGTH)
            note.tags = tags
            note.aiProcessed = true
            note.updatedAt = System.currentTimeMillis()

            val html = HtmlTemplate.render(
                title = note.title,
                account = note.account,
                publishTime = note.publishTime,
                sourceUrl = note.url,
                category = note.category,
                tags = note.tags,
                contentHtml = aiHtml,
            )
            File(noteDir(note), "note.html").writeText(html, Charsets.UTF_8)
            saveIndex(categories, notes)
            true
        }
    }

    /** 读取笔记原文全文（content.txt），供 AI 重写时作为输入。 */
    suspend fun readPlainText(note: Note): String = withContext(Dispatchers.IO) {
        val f = File(noteDir(note), "content.txt")
        if (f.isFile) runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("") else ""
    }

    /** 笔记 HTML 里是否已有"白话解读"段落。 */
    suspend fun hasEli5(note: Note): Boolean = withContext(Dispatchers.IO) {
        val f = File(noteDir(note), "note.html")
        f.isFile && runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("").contains("白话解读")
    }

    /** 把"白话解读"HTML 片段插入已有笔记（插在"核心要点"前，否则追加到正文末尾）。 */
    suspend fun insertEli5Section(id: String, fragment: String): Boolean = withContext(Dispatchers.IO) {
        val (categories, notes) = loadIndex()
        val note = notes.firstOrNull { it.id == id } ?: return@withContext false
        val f = File(noteDir(note), "note.html")
        if (!f.isFile) return@withContext false
        val html = f.readText(Charsets.UTF_8)
        if (html.contains("白话解读")) return@withContext false
        val anchor = html.indexOf("<h2>核心要点</h2>")
        val newHtml = when {
            anchor >= 0 -> html.substring(0, anchor) + fragment + "\n" + html.substring(anchor)
            else -> html.replace("</body>", fragment + "\n</body>")
        }
        if (newHtml == html) return@withContext false
        f.writeText(newHtml, Charsets.UTF_8)
        note.updatedAt = System.currentTimeMillis()
        saveIndex(categories, notes)
        true
    }

    /** 清理原文图片后把相关笔记的图片计数归零。 */
    @Synchronized
    fun markImagesCleaned(ids: Set<String>) {
        if (ids.isEmpty()) return
        val (categories, notes) = loadIndex()
        var changed = false
        val now = System.currentTimeMillis()
        notes.forEach {
            if (it.id in ids && it.imageCount != 0) {
                it.imageCount = 0
                it.updatedAt = now
                changed = true
            }
        }
        if (changed) saveIndex(categories, notes)
    }

    /** 更新单篇笔记的本地缩略图文件名（批量补全用）。 */
    @Synchronized
    fun updateThumb(id: String, thumb: String): Boolean {
        val (categories, notes) = loadIndex()
        val note = notes.firstOrNull { it.id == id } ?: return false
        note.thumb = thumb
        note.updatedAt = System.currentTimeMillis()
        saveIndex(categories, notes)
        return true
    }

    /** 按给定顺序重排分类列表；未提及的分类保持追加在末尾。 */
    @Synchronized
    fun reorderCategories(ordered: List<String>) {
        val (categories, notes) = loadIndex()
        val newCats = mutableListOf<String>()
        ordered.forEach { if (it in categories && it !in newCats) newCats += it }
        categories.forEach { if (it !in newCats) newCats += it }
        saveIndex(newCats, notes)
    }

    /** 更新单篇笔记的所属分类与手动排序键（目录页拖拽落点）。 */
    @Synchronized
    fun updateNoteOrder(id: String, category: String, sortOrder: Long): Boolean {
        val (categories, notes) = loadIndex()
        val note = notes.firstOrNull { it.id == id } ?: return false
        val cat = category.trim().ifBlank { note.category }
        if (cat !in categories) categories += cat
        note.category = cat
        note.sortOrder = sortOrder
        note.updatedAt = System.currentTimeMillis()
        saveIndex(categories, notes)
        return true
    }

    /**
     * 将一个分区（某目录下的一段连续笔记）整体重排：统一归入该目录并重新编号。
     * 用于相邻排序键无法取中点时的兜底。
     */
    @Synchronized
    fun applySectionOrder(category: String, orderedIds: List<String>) {
        val (categories, notes) = loadIndex()
        if (category !in categories) categories += category
        val byId = notes.associateBy { it.id }
        val now = System.currentTimeMillis()
        orderedIds.forEachIndexed { i, nid ->
            byId[nid]?.let {
                it.category = category
                it.sortOrder = (i + 1) * 1000L
                it.updatedAt = now
            }
        }
        saveIndex(categories, notes)
    }

    // ---------- 设备同步（手机 → 墨水屏） ----------

    /** 同步清单：分类顺序 + 已完成笔记的 id/updatedAt（占位与失败中的笔记不同步）。 */
    fun syncManifest(): Pair<List<String>, List<Note>> {
        val (categories, notes) = loadIndex()
        val done = notes.filter { it.pending == 0 && it.title != FAILED_TITLE }
        return categories to done
    }

    /** 读取一篇笔记的全部文件（导出 zip 用）：note.html / content.txt / 图片。 */
    fun noteFiles(note: Note): Map<String, ByteArray> {
        val dir = noteDir(note)
        val out = LinkedHashMap<String, ByteArray>()
        dir.listFiles()?.forEach { f ->
            if (f.isFile) out[f.name] = f.readBytes()
        }
        return out
    }

    /**
     * 同步导入：按 id 覆盖写入一条笔记（来自另一台设备的 export）。
     * 保留服务端的 updatedAt，避免回环更新。
     */
    suspend fun upsertSyncedNote(
        note: Note,
        html: String,
        plainText: String,
        files: Map<String, ByteArray>,
    ): Boolean = withContext(Dispatchers.IO) {
        val (categories, notes) = loadIndex()
        notes.removeAll { it.id == note.id }
        File(rootDir, note.id).deleteRecursively()
        textCache.remove(note.id)

        val cat = note.category.trim().ifBlank { DEFAULT_CATEGORY }
        if (cat !in categories) categories += cat
        note.category = cat

        val dir = File(rootDir, note.id)
        dir.mkdirs()
        File(dir, "note.html").writeText(html, Charsets.UTF_8)
        File(dir, "content.txt").writeText(plainText, Charsets.UTF_8)
        files.forEach { (name, bytes) ->
            // 防路径穿越：只取文件名部分
            val safe = File(name).name
            if (safe.isNotEmpty()) File(dir, safe).writeBytes(bytes)
        }

        notes.add(0, note)
        saveIndex(categories, notes)
        true
    }
}

fun Long.formatDate(): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(this))
