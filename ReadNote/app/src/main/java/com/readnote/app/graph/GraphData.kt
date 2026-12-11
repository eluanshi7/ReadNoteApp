package com.readnote.app.graph

import com.readnote.app.data.Note
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/** 计算笔记间相关性并生成图谱数据。 */
object GraphData {

    class Edge(val a: Int, val b: Int, val weight: Double)

    /** 标题字符二元组，用于无标签笔记的相关性兜底。 */
    private fun bigrams(s: String): Set<String> {
        val t = s.replace(Regex("\\s+"), "").lowercase()
        if (t.length < 2) return setOf(t)
        return (0 until t.length - 1).map { t.substring(it, it + 2) }.toSet()
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.intersect(b).size.toDouble()
        return inter / (a.size + b.size - inter)
    }

    /**
     * 生成图谱。
     * @param center 不为 null 时，只保留与 center 相关性最高的 [relatedLimit] 篇
     */
    fun build(notes: List<Note>, center: Note?, relatedLimit: Int = 30): Pair<JSONArray, JSONArray> {
        val selected: List<Note> = if (center == null) {
            notes
        } else {
            val centerBigrams = bigrams(center.title)
            val centerTags = center.tags.toSet()
            val scored = notes.filter { it.id != center.id }.map { n ->
                val sharedTags = n.tags.count { it in centerTags }
                val titleSim = jaccard(bigrams(n.title), centerBigrams)
                val score = sharedTags * 3.0 + titleSim * 6.0 +
                    (if (n.category == center.category) 1.0 else 0.0)
                n to score
            }.filter { it.second > 0.5 }
                .sortedByDescending { it.second }
                .take(relatedLimit)
                .map { it.first }
            listOf(center) + scored
        }

        val bigramCache = HashMap<String, Set<String>>()
        fun bg(n: Note) = bigramCache.getOrPut(n.id) { bigrams(n.title) }

        val degree = HashMap<Int, Int>()
        val edges = ArrayList<Edge>()
        for (i in selected.indices) {
            for (j in i + 1 until selected.size) {
                val a = selected[i]
                val b = selected[j]
                val sharedTags = a.tags.count { it in b.tags }
                val titleSim = jaccard(bg(a), bg(b))
                var score = sharedTags * 2.0 + titleSim * 6.0
                if (a.category == b.category) score += 0.5
                if (score >= 2.0 &&
                    (degree[i] ?: 0) < 12 && (degree[j] ?: 0) < 12
                ) {
                    edges += Edge(i, j, min(score, 8.0))
                    degree[i] = (degree[i] ?: 0) + 1
                    degree[j] = (degree[j] ?: 0) + 1
                }
            }
        }

        val nodesJson = JSONArray()
        selected.forEachIndexed { idx, n ->
            nodesJson.put(JSONObject().apply {
                put("idx", idx)
                put("id", n.id)
                put("title", n.title)
                put("category", n.category)
                put("center", center?.id == n.id)
            })
        }
        val edgesJson = JSONArray()
        edges.forEach { e ->
            edgesJson.put(JSONObject().apply {
                put("a", e.a)
                put("b", e.b)
                put("w", e.weight)
            })
        }
        return nodesJson to edgesJson
    }
}
