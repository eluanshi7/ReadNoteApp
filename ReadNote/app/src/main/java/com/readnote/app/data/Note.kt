package com.readnote.app.data

import org.json.JSONArray
import org.json.JSONObject

data class Note(
    val id: String,
    var title: String,
    var account: String,
    val url: String,
    var publishTime: String,
    val savedAt: Long,
    var category: String,
    var snippet: String,
    var imageCount: Int,
    var tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    /** 是否经过 AI 整理；false 表示保存的是原文，可在详情页一键 AI 整理。 */
    var aiProcessed: Boolean = false,
    /** 占位状态：0=正常，1=抓取中，2=AI 整理中（见 NoteStore.STAGE_*）。 */
    var pending: Int = 0,
    /** 最后修改时间（设备同步的增量依据）。 */
    var updatedAt: Long = 0,
    /** 目录页手动排序键；0 表示未手动排序（按保存时间倒序）。 */
    var sortOrder: Long = 0,
    /** 列表缩略图：笔记目录内的本地文件名；空表示无本地缩略图。 */
    var thumb: String = "",
    /** 列表缩略图：远程图片地址（本地没有时懒加载下载）。 */
    var thumbUrl: String = "",
) {
    /** 目录页排序键：升序排列，未手动排序时用 -savedAt（新笔记在前）。 */
    val orderKey: Long get() = if (sortOrder != 0L) sortOrder else -savedAt

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("account", account)
        put("url", url)
        put("publishTime", publishTime)
        put("savedAt", savedAt)
        put("category", category)
        put("snippet", snippet)
        put("imageCount", imageCount)
        put("tags", JSONArray(tags))
        put("pinned", pinned)
        put("sortOrder", sortOrder)
        put("thumb", thumb)
        put("thumbUrl", thumbUrl)
        put("aiProcessed", aiProcessed)
        put("pending", pending)
        put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = Note(
            id = o.getString("id"),
            title = o.getString("title"),
            account = o.optString("account", ""),
            url = o.optString("url", ""),
            publishTime = o.optString("publishTime", ""),
            savedAt = o.optLong("savedAt", 0L),
            category = o.optString("category", NoteStore.DEFAULT_CATEGORY),
            snippet = o.optString("snippet", ""),
            imageCount = o.optInt("imageCount", 0),
            tags = o.optJSONArray("tags")?.let { arr ->
                (0 until arr.length()).map { arr.getString(it) }
            } ?: emptyList(),
            pinned = o.optBoolean("pinned", false),
            sortOrder = o.optLong("sortOrder", 0L),
            thumb = o.optString("thumb", ""),
            thumbUrl = o.optString("thumbUrl", ""),
            aiProcessed = o.optBoolean("aiProcessed", false),
            pending = o.optInt("pending", 0),
            updatedAt = o.optLong("updatedAt", 0L),
        )
    }
}

data class FetchedImage(val remoteUrl: String, val localName: String)

data class FetchedArticle(
    val url: String,
    val title: String,
    val account: String,
    val publishTime: String,
    val contentHtml: String,
    val plainText: String,
    val images: List<FetchedImage>,
)
