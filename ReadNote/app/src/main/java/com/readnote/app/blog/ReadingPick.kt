package com.readnote.app.blog

import org.json.JSONObject

data class ReadingPick(
    val title: String,
    val url: String,
    val source: String,
    val date: String,
    val area: String,
    val takeawayZh: String,
    val takeawayEn: String,
    val tags: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title.trim())
        put("url", url.trim())
        put("source", source.trim())
        put("date", date)
        put("area", area)
        put("takeaway_zh", takeawayZh.trim())
        put("takeaway_en", takeawayEn.trim())
        put("tags", tags)
    }
}
