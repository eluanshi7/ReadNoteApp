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
import com.readnote.app.ai.AiQueue
import com.readnote.app.ai.AiQueueWorker
import com.readnote.app.data.ArticleFetcher
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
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

    /** 处理一篇占位笔记：先抓取并保存原文，再把 AI 整理交给 [AiQueueWorker]。 */
    private suspend fun processOne(context: Context, store: NoteStore, note: Note) {
        store.updatePending(note.id, NoteStore.STAGE_FETCH)
        val article = ArticleFetcher().fetch(note.url)

        val banner = when {
            !context.aiEnabled -> context.getString(R.string.banner_ai_disabled)
            context.apiKey.isBlank() -> context.getString(R.string.banner_no_key)
            else -> context.getString(R.string.banner_ai_queued)
        }
        store.completePlaceholder(note.id, article, warningBanner = banner)
        if (context.aiEnabled) {
            AiQueueWorker.enqueue(context, note.id, AiQueue.P_SHARE)
        }
    }
}
