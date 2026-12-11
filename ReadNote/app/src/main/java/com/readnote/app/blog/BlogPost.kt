package com.readnote.app.blog

import org.json.JSONObject

data class BlogPost(
    val slug: String,
    val title: String,
    val summary: String,
    val tags: List<String>,
    val status: String,
    val createdAt: String,
    val updatedAt: String,
    val publishedAt: String,
    val readingMinutes: Int,
    val url: String,
    val content: String = "",
) {
    val isDraft: Boolean get() = status == "draft"

    val displayDate: String
        get() = (publishedAt.ifBlank { updatedAt.ifBlank { createdAt } }).take(10)

    companion object {
        fun fromJson(o: JSONObject): BlogPost {
            val arr = o.optJSONArray("tags")
            val tags = arr?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
            return BlogPost(
                slug = o.optString("slug"),
                title = o.optString("title"),
                summary = o.optString("summary"),
                tags = tags,
                status = o.optString("status", "published"),
                createdAt = o.optString("created_at"),
                updatedAt = o.optString("updated_at"),
                publishedAt = o.optString("published_at"),
                readingMinutes = o.optInt("reading_minutes", 1),
                url = o.optString("url"),
                content = o.optString("content"),
            )
        }
    }
}
