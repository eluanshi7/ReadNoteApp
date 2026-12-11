package com.readnote.app.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.ZipInputStream

data class ImportReport(
    val imported: Int,
    val skipped: Int,
    val failed: Int,
    val backupFormat: Boolean,
)

object ImportUtils {

    /**
     * 从 zip 导入笔记，自动识别两种格式：
     * 1. 本 App 的备份包（根目录有 index.json）——完整恢复元数据和分类；
     * 2. 通用 HTML 打包（任意目录结构）——每个 .html 文件成为一条笔记，
     *    顶层文件夹名作为分类，<title> 作为标题。
     */
    suspend fun importZip(context: Context, uri: Uri, store: NoteStore): ImportReport =
        withContext(Dispatchers.IO) {
            // 先把 zip 全部读进内存（个人知识库量级，可控）
            val entries = LinkedHashMap<String, ByteArray>()
            context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && entry.size < 50L * 1024 * 1024) {
                            entries[entry.name.replace('\\', '/')] = zip.readBytes()
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: return@withContext ImportReport(0, 0, 1, false)

            val indexKey = entries.keys.firstOrNull {
                it == "index.json" || it == "notes/index.json" || it.endsWith("/index.json")
            }
            if (indexKey != null && entries.keys.any { it.endsWith("note.html") }) {
                importBackup(entries, indexKey, store)
            } else {
                importHtmlCollection(entries, store)
            }
        }

    // ---------- 本 App 备份格式 ----------

    private suspend fun importBackup(
        entries: Map<String, ByteArray>,
        indexKey: String,
        store: NoteStore,
    ): ImportReport {
        val prefix = indexKey.removeSuffix("index.json")
        val root = JSONObject(String(entries[indexKey]!!, Charsets.UTF_8))
        val arr: JSONArray = root.optJSONArray("notes") ?: return ImportReport(0, 0, 1, true)
        var imported = 0
        var skipped = 0
        var failed = 0
        for (i in 0 until arr.length()) {
            try {
                val old = Note.fromJson(arr.getJSONObject(i))
                if (store.existsByTitleAndUrl(old.title, old.url)) {
                    skipped++
                    continue
                }
                val htmlKey = "$prefix${old.id}/note.html"
                val txtKey = "$prefix${old.id}/content.txt"
                val html = entries[htmlKey]?.toString(Charsets.UTF_8)
                val text = entries[txtKey]?.toString(Charsets.UTF_8)
                    ?: html?.replace(Regex("<[^>]+>"), " ").orEmpty()
                store.saveRawNote(
                    title = old.title,
                    account = old.account,
                    url = old.url,
                    publishTime = old.publishTime,
                    savedAt = old.savedAt,
                    category = old.category,
                    fullPageHtml = html,
                    contentFragment = html?.let { null } ?: old.snippet,
                    plainText = text.ifBlank { old.snippet },
                )
                imported++
            } catch (e: Exception) {
                failed++
            }
        }
        return ImportReport(imported, skipped, failed, true)
    }

    // ---------- 通用 HTML 集合 ----------

    private suspend fun importHtmlCollection(
        entries: Map<String, ByteArray>,
        store: NoteStore,
    ): ImportReport {
        val htmlEntries = entries.filterKeys {
            it.lowercase().endsWith(".html") || it.lowercase().endsWith(".htm")
        }
        if (htmlEntries.isEmpty()) return ImportReport(0, 0, 1, false)

        var imported = 0
        var skipped = 0
        var failed = 0
        htmlEntries.forEach { (path, bytes) ->
            try {
                val html = String(bytes, Charsets.UTF_8)
                val title = Regex("<title[^>]*>(.*?)</title>", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)?.trim()
                    ?.replace(Regex("\\s+"), " ")
                    ?.ifBlank { null }
                    ?: path.substringAfterLast('/').substringBeforeLast('.')
                if (store.existsByTitleAndUrl(title, "")) {
                    skipped++
                    return@forEach
                }
                val segments = path.split('/').filter { it.isNotBlank() }
                val category = if (segments.size > 1) segments[segments.size - 2] else ""
                val text = html.replace(Regex("<script[^>]*>.*?</script>", RegexOption.DOT_MATCHES_ALL), " ")
                    .replace(Regex("<style[^>]*>.*?</style>", RegexOption.DOT_MATCHES_ALL), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ").trim()
                store.saveRawNote(
                    title = title,
                    account = "",
                    url = "",
                    publishTime = "",
                    savedAt = 0L,
                    category = category,
                    fullPageHtml = html,
                    contentFragment = null,
                    plainText = text,
                )
                imported++
            } catch (e: Exception) {
                failed++
            }
        }
        return ImportReport(imported, skipped, failed, false)
    }
}
