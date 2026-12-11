package com.readnote.app.weekly

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.ai.LlmClient
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiEffort
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
import com.readnote.app.data.Settings.model
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 每周五 18:00 前后执行：生成阅读周报 + 刷新置顶导航目录。 */
class WeeklyReportWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            runTask()
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }

    private suspend fun runTask() {
        val store = NoteStore(applicationContext)
        val key = applicationContext.apiKey

        // 1) 阅读周报：本周新笔记（排除导航与既往周报）
        if (key.isNotBlank() && applicationContext.aiEnabled) {
            val weekAgo = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
            val weekNotes = store.all().filter {
                it.savedAt >= weekAgo &&
                    it.id != NoteStore.NAV_NOTE_ID &&
                    it.category != NoteStore.NAV_CATEGORY &&
                    it.category != NoteStore.WEEKLY_CATEGORY
            }
            if (weekNotes.isNotEmpty()) {
                val html = LlmClient(applicationContext, key, applicationContext.model, applicationContext.aiEffort)
                    .weeklyReport(weekNotes.map { it.title to it.snippet })
                val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                val plain = html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                store.saveRawNote(
                    title = "阅读周报 $stamp",
                    account = "自动生成",
                    url = "",
                    publishTime = stamp,
                    savedAt = System.currentTimeMillis(),
                    category = NoteStore.WEEKLY_CATEGORY,
                    fullPageHtml = null,
                    contentFragment = html,
                    plainText = plain,
                    tags = listOf("周报"),
                )
            }
        }

        // 2) 导航目录：置顶、固定 ID 每周覆盖更新
        store.saveRawNote(
            title = "导航目录",
            account = "自动更新",
            url = "",
            publishTime = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date()),
            savedAt = System.currentTimeMillis(),
            category = NoteStore.NAV_CATEGORY,
            fullPageHtml = null,
            contentFragment = buildNavHtml(store),
            plainText = buildNavText(store),
            pinned = true,
            fixedId = NoteStore.NAV_NOTE_ID,
        )
    }

    private fun buildNavHtml(store: NoteStore): String {
        val counts = store.categoryCounts()
        val notes = store.all()
        val sb = StringBuilder()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        sb.append("<p><em>每周五自动更新 · 上次更新 ").append(stamp).append(" · 共 ")
            .append(notes.size).append(" 篇</em></p>")
        store.categories().forEach { cat ->
            if (cat == NoteStore.NAV_CATEGORY) return@forEach
            val inCat = notes.filter { it.category == cat }
            if (inCat.isEmpty()) return@forEach
            sb.append("<h2>").append(escape(cat)).append("（").append(inCat.size).append("）</h2><ul>")
            inCat.forEach { n ->
                sb.append("<li><a href=\"readnote://note/").append(n.id).append("\">")
                    .append(escape(n.title)).append("</a></li>")
            }
            sb.append("</ul>")
        }
        return sb.toString()
    }

    private fun buildNavText(store: NoteStore): String {
        val notes = store.all()
        return notes.joinToString(" ") { it.title + " " + it.category }
    }

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    companion object {
        private const val WORK_NAME = "weekly_reading_report"

        /** 注册周期性任务；已存在则保留原调度。 */
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<WeeklyReportWorker>(7, TimeUnit.DAYS)
                .setConstraints(constraints)
                .setInitialDelay(msUntilNextFriday(), TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        }

        /** 距离下一个周五 18:00 的毫秒数。 */
        private fun msUntilNextFriday(): Long {
            val now = Calendar.getInstance()
            val next = now.clone() as Calendar
            next.set(Calendar.HOUR_OF_DAY, 18)
            next.set(Calendar.MINUTE, 0)
            next.set(Calendar.SECOND, 0)
            next.set(Calendar.MILLISECOND, 0)
            while (next.get(Calendar.DAY_OF_WEEK) != Calendar.FRIDAY || next.before(now)) {
                next.add(Calendar.DAY_OF_YEAR, 1)
                next.set(Calendar.HOUR_OF_DAY, 18)
            }
            return (next.timeInMillis - now.timeInMillis).coerceAtLeast(60_000L)
        }
    }
}
