package com.readnote.app.share

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.R
import com.readnote.app.ai.AiRateLimitException
import com.readnote.app.ai.LlmClient
import com.readnote.app.data.ArticleFetcher
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiDiagram
import com.readnote.app.data.Settings.aiEffort
import com.readnote.app.data.Settings.aiEli5
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
import com.readnote.app.data.Settings.model
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 分享队列「抽水机」：占位笔记本身就是队列（按创建时间排序），
 * Worker 启动后逐篇处理最早的待处理占位，直到队列清空。
 * 快速连发、进程被杀、个别失败都不会丢任务：
 * - kick() 用 KEEP 语义，运行中不重复启动，没在跑就拉起；
 * - 首页发现有待处理占位时会自动 kick 自愈。
 */
class ShareProcessWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    companion object {
        const val UNIQUE_NAME = "share_drain_queue"
        private const val LEGACY_UNIQUE_NAME = "share_queue"
        private const val MAX_FETCH_ATTEMPTS = 3
        private const val MAX_AI_ATTEMPTS = 3
        /** 限流型错误恢复慢（按分钟计），给更多轮次。 */
        private const val MAX_RATE_LIMIT_ATTEMPTS = 5

        /** 唤醒队列处理；已有实例在跑时为空操作。 */
        fun kick(context: Context) {
            val wm = WorkManager.getInstance(context)
            // 清理旧版本的任务链，避免卡死的旧任务挡路
            wm.cancelUniqueWork(LEGACY_UNIQUE_NAME)
            val req = OneTimeWorkRequestBuilder<ShareProcessWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            wm.enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, req)
        }

        /** 强制重启队列：取消（可能已僵尸的）任务后重新拉起。占位笔记状态持久化，重做是安全的。 */
        fun restart(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(LEGACY_UNIQUE_NAME)
            wm.cancelUniqueWork(UNIQUE_NAME)
            val req = OneTimeWorkRequestBuilder<ShareProcessWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            wm.enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.REPLACE, req)
        }
    }

    override suspend fun doWork(): Result {
        val context = applicationContext
        val store = NoteStore(context)
        val attempts = HashMap<String, Int>()

        // 两次确认队列空了才退出，防止与新入队的占位产生竞态
        var idleRounds = 0
        while (true) {
            val next = store.nextPendingPlaceholder()
            if (next == null) {
                idleRounds++
                if (idleRounds >= 2) break
                delay(800)
                continue
            }
            idleRounds = 0
            try {
                processOne(context, store, next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val n = (attempts[next.id] ?: 0) + 1
                attempts[next.id] = n
                if (n >= MAX_FETCH_ATTEMPTS) {
                    store.failPlaceholder(
                        next.id, e.message ?: context.getString(R.string.share_failed)
                    )
                } else {
                    // 抓取类失败：退避后重试同一篇
                    store.updatePending(next.id, NoteStore.STAGE_FETCH)
                    delay(15_000L * n)
                }
            }
            delay(1500) // 篇间间隔，避免连续请求触发限流
        }
        return Result.success()
    }

    /** 处理一篇占位笔记；只有抓取阶段的异常会向上抛（交给重试逻辑）。 */
    private suspend fun processOne(context: Context, store: NoteStore, note: Note) {
        store.updatePending(note.id, NoteStore.STAGE_FETCH)
        val article = ArticleFetcher().fetch(note.url)

        if (!context.aiEnabled) {
            store.completePlaceholder(
                note.id, article,
                warningBanner = context.getString(R.string.banner_ai_disabled),
            )
            return
        }

        val key = context.apiKey
        if (key.isBlank()) {
            store.completePlaceholder(
                note.id, article,
                warningBanner = context.getString(R.string.banner_no_key),
            )
            return
        }

        store.updatePending(note.id, NoteStore.STAGE_AI)
        val candidates = store.categories().filter {
            it != NoteStore.DEFAULT_CATEGORY &&
                it != NoteStore.NAV_CATEGORY &&
                it != NoteStore.WEEKLY_CATEGORY
        }
        // AI 整理：失败自动退避重试（限流按服务端建议等待、重试更多轮），最后才降级存原文
        var lastError: Exception? = null
        var aiAttempt = 0
        while (true) {
            aiAttempt++
            try {
                val ai = LlmClient(key, context.model, context.aiEffort)
                    .summarize(article, candidates, context.aiEli5, context.aiDiagram)
                store.completePlaceholder(
                    note.id, article,
                    overrideContentHtml = ai.html,
                    overridePlainText = ai.plainText,
                    suggestedCategory = ai.category,
                    tags = ai.tags,
                )
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiRateLimitException) {
                lastError = e
                if (aiAttempt >= MAX_RATE_LIMIT_ATTEMPTS) break
                delay(e.retryAfterSec.coerceIn(15, 120) * 1000L)
            } catch (e: Exception) {
                lastError = e
                if (aiAttempt >= MAX_AI_ATTEMPTS) break
                delay(20_000L * aiAttempt)
            }
        }
        // 重试后仍失败：保底存原文，并在笔记顶部写明原因
        store.completePlaceholder(
            note.id, article,
            warningBanner = context.getString(
                R.string.banner_ai_failed, lastError?.message ?: ""
            ),
        )
    }
}
