package com.readnote.app.blog

import org.json.JSONObject

data class BlogDraft(
    val title: String,
    val content: String,
    val summary: String,
    val tags: String,
    val publish: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title.trim())
        put("content", content)
        put("summary", summary.trim())
        put("tags", tags)
        put("status", if (publish) "published" else "draft")
    }

    fun toStorageJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("content", content)
        put("summary", summary)
        put("tags", tags)
        put("publish", publish)
    }

    companion object {
        fun fromStorageJson(o: JSONObject): BlogDraft = BlogDraft(
            title = o.optString("title"),
            content = o.optString("content"),
            summary = o.optString("summary"),
            tags = o.optString("tags"),
            publish = o.optBoolean("publish", true),
        )

        fun fromPost(p: BlogPost): BlogDraft = BlogDraft(
            title = p.title,
            content = p.content,
            summary = p.summary,
            tags = p.tags.joinToString(", "),
            publish = !p.isDraft,
        )
    }
}
