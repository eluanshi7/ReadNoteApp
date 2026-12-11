package com.readnote.app.ai

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.data.FetchedArticle
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiDiagram
import com.readnote.app.data.Settings.aiEffort
import com.readnote.app.data.Settings.aiEli5
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
import com.readnote.app.data.Settings.model
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * 自动补漏：定期扫描"只有原文、AI 整理失败"的笔记，静默重试 AI 整理。
 * 每 6 小时一轮、每轮最多 20 篇（最老的优先）；撞上限流就等一轮，
 * 还限流就结束本轮——下一轮周期任务会接着补。
 */
class RetryRawNotesWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!applicationContext.aiEnabled) return Result.success()
        val key = applicationContext.apiKey
        if (key.isBlank()) return Result.success()
        val store = NoteStore(applicationContext)
        val llm = LlmClient(key, applicationContext.model, applicationContext.aiEffort)
        val eli5 = applicationContext.aiEli5
        val diagram = applicationContext.aiDiagram
        val candidates = store.categories().filter {
            it != NoteStore.DEFAULT_CATEGORY &&
                it != NoteStore.NAV_CATEGORY &&
                it != NoteStore.WEEKLY_CATEGORY
        }

        val rawNotes = store.all().filter {
            !it.aiProcessed && it.pending == 0 &&
                it.id != NoteStore.NAV_NOTE_ID &&
                it.category != NoteStore.NAV_CATEGORY &&
                it.category != NoteStore.WEEKLY_CATEGORY
        }.sortedBy { it.savedAt }

        var processed = 0
        for (note in rawNotes) {
            if (processed >= MAX_PER_RUN) break
            val text = store.readPlainText(note)
            if (text.length < 300) continue
            val article = FetchedArticle(
                url = note.url,
                title = note.title,
                account = note.account,
                publishTime = note.publishTime,
                contentHtml = "",
                plainText = text,
                images = emptyList(),
            )
            try {
                val ai = llm.summarize(article, candidates, eli5, diagram)
                store.applyAiRewrite(note.id, ai.html, ai.plainText, ai.category, ai.tags)
                processed++
            } catch (e: AiRateLimitException) {
                // 限流：按服务端建议等一轮再试一次，还不行就结束本轮
                delay(e.retryAfterSec.coerceIn(15, 120) * 1000L)
                try {
                    val ai = llm.summarize(article, candidates, eli5, diagram)
                    store.applyAiRewrite(note.id, ai.html, ai.plainText, ai.category, ai.tags)
                    processed++
                } catch (e2: Exception) {
                    break
                }
            } catch (e: Exception) {
                // 单篇失败跳过，继续下一篇
            }
            delay(2000)
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "retry_raw_notes"
        private const val MAX_PER_RUN = 20

        /** 注册周期性任务（6 小时一轮）；已存在则保留原调度。 */
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<RetryRawNotesWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        }
    }
}
