package com.readnote.app.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.random.Random

/**
 * 推荐策略（简化版抖音逻辑）：
 * 1. 新近度加权：近 7 天的笔记权重 ×3，近 30 天 ×2，更早 ×1（新内容更容易被刷到）；
 * 2. 加权随机抽样（Efraimidis-Spirakis）：以当天日期为种子，一天内推荐稳定，明天换新；
 * 3. 类目多样性打散：抽样结果按类目轮转交错，避免同主题笔记扎堆连播。
 */
object Recommender {

    fun daily(store: NoteStore, limit: Int = 30): List<Note> {
        val pool = store.all().filter {
            it.pending == 0 &&
                it.title != NoteStore.FAILED_TITLE &&
                it.category != NoteStore.NAV_CATEGORY &&
                it.snippet.isNotBlank()
        }
        if (pool.size <= limit) return interleaveByCategory(pool)

        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val rand = Random(day.hashCode().toLong())
        val now = System.currentTimeMillis()
        val week = 7L * 24 * 3600 * 1000
        val month = 30L * 24 * 3600 * 1000

        // 加权随机抽样：key = -ln(u) / weight，key 越小越优先
        val sampled = pool
            .map { note ->
                val age = now - note.savedAt
                val weight = when {
                    age < week -> 3.0
                    age < month -> 2.0
                    else -> 1.0
                }
                val u = rand.nextDouble().coerceIn(1e-9, 1.0)
                note to (-ln(u) / weight)
            }
            .sortedBy { it.second }
            .take(limit)
            .map { it.first }

        return interleaveByCategory(sampled)
    }

    /** 类目轮转交错：同类目不连排（置顶/导航除外）。 */
    private fun interleaveByCategory(notes: List<Note>): List<Note> {
        val groups = notes.groupBy { it.category }.toMutableMap()
        val order = groups.keys.shuffled(Random(notes.size.toLong()))
        val result = mutableListOf<Note>()
        var remaining = notes.size
        while (remaining > 0) {
            for (cat in order) {
                val list = groups[cat]
                if (!list.isNullOrEmpty()) {
                    result += list.first()
                    groups[cat] = list.drop(1)
                    remaining--
                }
            }
        }
        return result
    }
}
