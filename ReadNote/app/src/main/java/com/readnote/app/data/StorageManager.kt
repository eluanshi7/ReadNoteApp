package com.readnote.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** 存储占用统计与原文图片清理。 */
class StorageManager(private val store: NoteStore) {

    data class Stats(
        val noteCount: Int,
        val totalBytes: Long,
        val imageBytes: Long,
        val imageCount: Int,
    )

    data class CleanResult(
        val freedBytes: Long,
        val removedFiles: Int,
        val touchedNotes: Int,
    )

    suspend fun computeStats(): Stats = withContext(Dispatchers.IO) {
        val notes = store.all()
        var total = 0L
        var imgBytes = 0L
        var imgCount = 0
        store.rootDir.walkTopDown().forEach { f ->
            if (f.isFile) {
                val len = f.length()
                total += len
                if (f.extension.lowercase() in IMG_EXTS) {
                    imgBytes += len
                    imgCount++
                }
            }
        }
        Stats(notes.size, total, imgBytes, imgCount)
    }

    /**
     * 清理所有笔记目录中的原文图片：
     * 保留列表缩略图（thumb 字段与懒加载缓存）与全部文字；
     * 同时重写 note.html，移除指向本地图片的 <img> 标签（远程图保留）。
     */
    suspend fun cleanupImages(): CleanResult = withContext(Dispatchers.IO) {
        val notes = store.all()
        var freed = 0L
        var removed = 0
        var touched = 0
        val touchedIds = mutableSetOf<String>()

        notes.forEach { note ->
            val dir = store.noteDir(note)
            val keep = setOf(note.thumb, THUMB_CACHE).filter { it.isNotEmpty() }.toSet()
            val targets = dir.listFiles()?.filter {
                it.isFile && it.extension.lowercase() in IMG_EXTS && it.name !in keep
            }.orEmpty()
            if (targets.isEmpty()) return@forEach

            targets.forEach { f ->
                freed += f.length()
                if (f.delete()) removed++ else freed -= f.length()
            }

            // 移除 HTML 中指向本地图片的标签，避免详情页出现破图
            val htmlFile = File(dir, "note.html")
            if (htmlFile.isFile) {
                runCatching {
                    val html = htmlFile.readText(Charsets.UTF_8)
                    val cleaned = html.replace(IMG_TAG_REGEX) { m ->
                        val src = SRC_REGEX.find(m.value)?.groupValues?.get(1)
                        if (src != null && src.startsWith("http")) m.value else ""
                    }
                    htmlFile.writeText(cleaned, Charsets.UTF_8)
                }
            }
            touched++
            touchedIds += note.id
        }

        store.markImagesCleaned(touchedIds)
        CleanResult(freed, removed, touched)
    }

    companion object {
        private val IMG_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif")
        private const val THUMB_CACHE = "thumb_dl.img"
        private val IMG_TAG_REGEX = Regex("<img[^>]*>")
        private val SRC_REGEX = Regex("src=\"([^\"]*)\"")

        fun formatSize(bytes: Long): String = when {
            bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
            bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
            bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
