package com.readnote.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import com.readnote.app.data.ArticleFetcher
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors

/**
 * 列表缩略图加载器：内存缓存 → 笔记目录本地图 → 远程图懒下载（写回笔记目录缓存）。
 * 微信图片带 Referer 下载；下载失败的笔记在本次运行内不再重试。
 */
object ThumbLoader {

    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    private val cache = object : LruCache<String, Bitmap>(8 * 1024) { // 8MB，按 KB 计
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val failed = Collections.synchronizedSet(mutableSetOf<String>())

    /** 清空失败标记（批量补全后调用，让懒加载可以重试）。 */
    fun reset() {
        failed.clear()
    }

    private val IMG_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif")
    private const val THUMB_CACHE_NAME = "thumb_dl.img"

    /** 绑定到容器+ImageView；没有可用缩略图时容器保持隐藏。 */
    fun load(container: View, iv: ImageView, store: NoteStore, note: Note) {
        iv.tag = note.id
        val cached = cache.get(note.id)
        if (cached != null) {
            iv.setImageBitmap(cached)
            container.visibility = View.VISIBLE
            return
        }
        iv.setImageDrawable(null)
        container.visibility = View.GONE
        if (note.id in failed) return

        executor.execute {
            val bmp = resolve(store, note)
            if (bmp != null) {
                cache.put(note.id, bmp)
                main.post {
                    if (iv.tag == note.id) {
                        iv.setImageBitmap(bmp)
                        container.visibility = View.VISIBLE
                    }
                }
            } else if (note.id !in failed) {
                // 本地没有且远程也拿不到：标记失败，避免反复请求
                failed += note.id
            }
        }
    }

    private fun resolve(store: NoteStore, note: Note): Bitmap? {
        val dir = store.noteDir(note)
        // 1) 指定的本地缩略图
        if (note.thumb.isNotEmpty()) {
            decode(File(dir, note.thumb))?.let { return it }
        }
        // 2) 笔记目录里的任意图片（老版本保存的原文图）
        dir.listFiles()?.firstOrNull {
            it.isFile && it.name != THUMB_CACHE_NAME &&
                it.extension.lowercase() in IMG_EXTS
        }?.let { f -> decode(f)?.let { return it } }
        // 3) 已缓存的远程下载结果
        val cacheFile = File(dir, THUMB_CACHE_NAME)
        decode(cacheFile)?.let { return it }
        // 4) 远程图：优先 thumbUrl，其次解析 note.html 第一张图
        if (note.id in failed) return null
        val url = note.thumbUrl.ifBlank {
            val htmlFile = File(dir, "note.html")
            if (htmlFile.isFile) {
                runCatching { htmlFile.readText(Charsets.UTF_8) }.getOrNull()
                    ?.let { NoteStore.extractFirstImage(it) }
                    ?.takeIf { it.startsWith("http") }
            } else null
        } ?: return null

        val bytes = runCatching {
            runBlocking { ArticleFetcher().downloadImage(url, "https://mp.weixin.qq.com/") }
        }.getOrNull()
        if (bytes != null && bytes.size > 200) {
            runCatching { cacheFile.writeBytes(bytes) }
            decode(cacheFile)?.let { return it }
        }
        return null
    }

    private fun decode(f: File): Bitmap? {
        if (!f.isFile || f.length() < 100) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 240) sample *= 2
            BitmapFactory.decodeFile(
                f.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Exception) {
            null
        }
    }
}
