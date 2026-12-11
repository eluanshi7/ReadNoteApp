package com.readnote.app.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object AiQueue {
    const val P_SHARE = 0
    const val P_MANUAL = 1
    const val P_BACKFILL = 2
    const val P_REFRESH = 3
    const val MAX_ATTEMPTS = 4
    private const val MAX_TOTAL_ATTEMPTS = 12
    private const val SLOW_RETRY_MS = 6 * 60 * 60 * 1000L
    private const val LEASE_MS = 10 * 60 * 1000L
    private const val FAILED_RETRY_AFTER_MS = 7 * 24 * 60 * 60 * 1000L

    data class Job(
        val noteId: String,
        var priority: Int,
        val enqueuedAt: Long,
        var attempts: Int = 0,
        var notBefore: Long = 0L,
        var leaseUntil: Long = 0L,
        var lastError: String = "",
    )

    data class Stats(
        val waiting: Int,
        val running: Int,
        val share: Int,
        val refresh: Int,
        val failed: Int,
        val nextAt: Long,
        val background: Int = 0,
    )

    private data class State(
        val jobs: MutableList<Job>,
        val failed: MutableMap<String, Pair<Long, String>>,
    )

    private fun file(c: Context): File = File(c.applicationContext.filesDir, "ai_queue.json")

    @Synchronized
    private fun <T> edit(c: Context, block: (State) -> T): T {
        val st = load(c)
        val result = block(st)
        save(c, st)
        return result
    }

    @Synchronized
    private fun <T> read(c: Context, block: (State) -> T): T = block(load(c))

    private fun load(c: Context): State {
        val f = file(c)
        if (!f.isFile) return State(mutableListOf(), linkedMapOf())
        return runCatching {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("jobs") ?: JSONArray()
            val failedObj = root.optJSONObject("failed") ?: JSONObject()
            val jobs = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Job(
                    noteId = o.getString("id"),
                    priority = o.optInt("p", P_BACKFILL),
                    enqueuedAt = o.optLong("at"),
                    attempts = o.optInt("n"),
                    notBefore = o.optLong("nb"),
                    leaseUntil = o.optLong("lease"),
                    lastError = o.optString("error"),
                )
            }.toMutableList()
            val failed = linkedMapOf<String, Pair<Long, String>>()
            failedObj.keys().forEach { k ->
                val o = failedObj.getJSONObject(k)
                failed[k] = o.optLong("at") to o.optString("error")
            }
            State(jobs, failed)
        }.getOrElse {
            runCatching { f.renameTo(File(f.parentFile, f.name + ".bad")) }
            State(mutableListOf(), linkedMapOf())
        }
    }

    private fun save(c: Context, st: State) {
        val root = JSONObject()
        val arr = JSONArray()
        st.jobs.forEach { j ->
            arr.put(
                JSONObject()
                    .put("id", j.noteId)
                    .put("p", j.priority)
                    .put("at", j.enqueuedAt)
                    .put("n", j.attempts)
                    .put("nb", j.notBefore)
                    .put("lease", j.leaseUntil)
                    .put("error", j.lastError)
            )
        }
        root.put("jobs", arr)
        val failedObj = JSONObject()
        st.failed.forEach { (k, v) ->
            failedObj.put(k, JSONObject().put("at", v.first).put("error", v.second))
        }
        root.put("failed", failedObj)
        val f = file(c)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        tmp.renameTo(f)
    }

    fun enqueue(c: Context, noteId: String, priority: Int, force: Boolean = priority <= P_MANUAL): Boolean =
        edit(c) { st ->
            val now = System.currentTimeMillis()
            if (!force) {
                val failedAt = st.failed[noteId]
                if (failedAt != null && now - failedAt.first < FAILED_RETRY_AFTER_MS) return@edit false
            }
            st.failed.remove(noteId)
            val existing = st.jobs.firstOrNull { it.noteId == noteId }
            if (existing != null) {
                if (priority < existing.priority) existing.priority = priority
                if (force) {
                    existing.notBefore = 0L
                    existing.attempts = 0
                }
                return@edit false
            }
            st.jobs.add(Job(noteId, priority, now))
            true
        }

    fun isFailed(c: Context, noteId: String): Boolean = read(c) { it.failed.containsKey(noteId) }

    fun contains(c: Context, noteId: String): Boolean = read(c) { st -> st.jobs.any { it.noteId == noteId } }

    fun claim(c: Context, maxPriority: Int = P_REFRESH): Job? = edit(c) { st ->
        val now = System.currentTimeMillis()
        val job = st.jobs
            .filter { it.notBefore <= now && it.leaseUntil <= now && it.priority <= maxPriority }
            .minWithOrNull(compareBy<Job> { it.priority }.thenBy { it.enqueuedAt })
        if (job != null) {
            job.leaseUntil = now + LEASE_MS
            job.copy()
        } else null
    }

    fun done(c: Context, noteId: String): Boolean = edit(c) { st ->
        st.jobs.removeAll { it.noteId == noteId }
    }

    fun release(c: Context, noteId: String, notBefore: Long = 0L) {
        edit(c) { st ->
            st.jobs.firstOrNull { it.noteId == noteId }?.let {
                it.leaseUntil = 0L
                it.notBefore = notBefore
            }
        }
    }

    fun retryLater(c: Context, noteId: String, error: String): Boolean = edit(c) { st ->
        val job = st.jobs.firstOrNull { it.noteId == noteId } ?: return@edit false
        job.attempts++
        job.lastError = error
        job.leaseUntil = 0L
        val now = System.currentTimeMillis()
        if (job.attempts >= MAX_TOTAL_ATTEMPTS) {
            st.jobs.remove(job)
            st.failed[noteId] = now to error
            return@edit false
        }
        job.notBefore = if (job.attempts >= MAX_ATTEMPTS) {
            now + SLOW_RETRY_MS
        } else {
            now + ((1L shl ((job.attempts - 1) * 2)) * 60_000L)
        }
        true
    }

    fun fail(c: Context, noteId: String, error: String) {
        edit(c) { st ->
            st.jobs.removeAll { it.noteId == noteId }
            st.failed[noteId] = System.currentTimeMillis() to error
        }
    }

    fun forget(c: Context, noteId: String): Pair<Long, String>? = edit(c) { st ->
        st.jobs.removeAll { it.noteId == noteId }
        st.failed.remove(noteId)
    }

    fun cancelPriority(c: Context, priority: Int): Int = edit(c) { st ->
        val now = System.currentTimeMillis()
        val targets = st.jobs.filter { it.priority == priority && it.leaseUntil <= now }
        st.jobs.removeAll(targets.toSet())
        targets.size
    }

    fun stats(c: Context): Stats = read(c) { st ->
        val now = System.currentTimeMillis()
        Stats(
            waiting = st.jobs.count { it.leaseUntil <= now },
            running = st.jobs.count { it.leaseUntil > now },
            share = st.jobs.count { it.priority == P_SHARE },
            refresh = st.jobs.count { it.priority == P_REFRESH },
            failed = st.failed.size,
            nextAt = st.jobs.minOfOrNull { maxOf(it.notBefore, it.leaseUntil) } ?: 0L,
            background = st.jobs.count { it.priority >= P_BACKFILL },
        )
    }

    fun failure(c: Context, noteId: String): String? = read(c) { it.failed[noteId]?.second }
}
