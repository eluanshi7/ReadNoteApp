package com.readnote.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 批量补全老笔记的缩略图：
 * 从笔记的 url 字段或正文（note.html / content.txt）中提取公众号原文链接，
 * 重新抓取原文并下载第一张图片到笔记目录，再更新索引中的 thumb 字段。
 */
class ThumbBackfill(private val store: NoteStore) {

    data class Result(
        val ok: Int,
        val noLink: Int,
        val failed: Int,
        val skipped: Int,
        val cancelled: Boolean,
    )

    /** 缺少本地缩略图、可能需要补全的笔记数（快速估算，供提示用）。 */
    fun countMissing(): Int {
        val imgExts = setOf("jpg", "jpeg", "png", "webp", "gif")
        return store.all().count { note ->
            note.id != NoteStore.NAV_NOTE_ID && note.pending == 0 && note.thumb.isEmpty() &&
                store.noteDir(note).listFiles()?.any {
                    it.isFile && it.extension.lowercase() in imgExts
                } != true
        }
    }

    suspend fun run(
        onProgress: suspend (done: Int, total: Int, title: String) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        val fetcher = ArticleFetcher()
        val imgExts = setOf("jpg", "jpeg", "png", "webp", "gif")
        val notes = store.all().filter { it.id != NoteStore.NAV_NOTE_ID && it.pending == 0 }
        val total = notes.size
        var ok = 0
        var noLink = 0
        var failed = 0
        var skipped = 0
        var cancelled = false

        notes.forEachIndexed { i, note ->
            try {
                ensureActive()
            } catch (e: CancellationException) {
                cancelled = true
                return@withContext Result(ok, noLink, failed, skipped, cancelled = true)
            }
            onProgress(i + 1, total, note.title)

            val dir = store.noteDir(note)
            val hasLocalImg = note.thumb.isNotEmpty() || dir.listFiles()?.any {
                it.isFile && it.extension.lowercase() in imgExts
            } == true
            if (hasLocalImg) {
                skipped++
                return@forEachIndexed
            }

            // 找微信原文链接：优先 url 字段，其次正文
            var wxUrl = note.url.takeIf { it.contains("mp.weixin.qq.com") }
            if (wxUrl == null) {
                val htmlFile = File(dir, "note.html")
                val textFile = File(dir, "content.txt")
                val text = when {
                    htmlFile.isFile -> runCatching { htmlFile.readText(Charsets.UTF_8) }.getOrNull()
                    textFile.isFile -> runCatching { textFile.readText(Charsets.UTF_8) }.getOrNull()
                    else -> null
                }
                wxUrl = text?.let { NoteStore.extractWechatUrl(it) }
            }
            if (wxUrl == null) {
                noLink++
                return@forEachIndexed
            }

            try {
                val article = fetcher.fetch(wxUrl)
                val img = article.images.firstOrNull()
                val bytes = img?.let { fetcher.downloadImage(it.remoteUrl, wxUrl) }
                if (img != null && bytes != null && bytes.size > 200) {
                    File(dir, img.localName).writeBytes(bytes)
                    store.updateThumb(note.id, img.localName)
                    ok++
                } else {
                    failed++
                }
            } catch (e: CancellationException) {
                cancelled = true
                return@withContext Result(ok, noLink, failed, skipped, cancelled = true)
            } catch (_: Exception) {
                failed++
            }
            delay(400) // 控制频率，避免被微信限流
        }
        Result(ok, noLink, failed, skipped, cancelled)
    }
}
