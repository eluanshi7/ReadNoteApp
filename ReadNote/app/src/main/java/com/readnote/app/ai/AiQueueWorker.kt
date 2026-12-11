package com.readnote.app.ai

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.data.FetchedArticle
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiDiagram
import com.readnote.app.data.Settings.aiEffort
import com.readnote.app.data.Settings.aiEli5
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
import com.readnote.app.data.Settings.model
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

class AiQueueWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!ctx.aiEnabled || ctx.apiKey.isBlank()) return Result.success()
        val store = NoteStore(ctx)
        val started = System.currentTimeMillis()

        while (System.currentTimeMillis() - started < RUN_BUDGET_MS) {
            if (AiGovernor.pause(ctx) != AiGovernor.Pause.NONE) return Result.success()
            val cooldownMs = AiGovernor.cooldownRemainingMs(ctx)
            if (cooldownMs > 0) {
                schedule(ctx, cooldownMs + 1000L, id)
                return Result.success()
            }
            val maxPriority = if (AiGovernor.backgroundBudgetExceeded(ctx)) AiQueue.P_MANUAL else AiQueue.P_REFRESH
            val jobs = (0 until AiGovernor.concurrency()).mapNotNull { AiQueue.claim(ctx, maxPriority) }
            if (jobs.isEmpty()) {
                val stats = AiQueue.stats(ctx)
                val delayMs = when {
                    AiGovernor.backgroundBudgetExceeded(ctx) && stats.background > 0 && stats.share == 0 ->
                        msUntilTomorrow()
                    stats.nextAt > 0 -> (stats.nextAt - System.currentTimeMillis()).coerceAtLeast(5000L)
                    else -> 0L
                }
                if (delayMs > 0) schedule(ctx, delayMs, id)
                return Result.success()
            }
            coroutineScope {
                jobs.map { job -> async { runJob(ctx, store, job) } }.awaitAll()
            }
            delay(GAP_MS)
        }
        schedule(ctx, 5000L, id)
        return Result.success()
    }

    private suspend fun runJob(ctx: Context, store: NoteStore, job: AiQueue.Job) {
        val note = store.get(job.noteId)
        if (note == null || note.pending > 0) {
            if (note == null) AiQueue.forget(ctx, job.noteId)
            else AiQueue.release(ctx, job.noteId, System.currentTimeMillis() + 30_000L)
            return
        }
        val sig = signature(ctx)
        if (job.priority == AiQueue.P_REFRESH && note.aiProcessed &&
            (note.aiSig == sig || note.aiSig.isEmpty())
        ) {
            AiQueue.done(ctx, job.noteId)
            return
        }
        try {
            val plainText = store.readPlainText(note)
            val article = FetchedArticle(
                url = note.url,
                title = note.title,
                account = note.account,
                publishTime = note.publishTime,
                contentHtml = "",
                plainText = plainText,
                images = emptyList(),
            )
            val candidates = store.categories().filter {
                it != NoteStore.DEFAULT_CATEGORY &&
                    it != NoteStore.NAV_CATEGORY &&
                    it != NoteStore.WEEKLY_CATEGORY
            }
            val llm = LlmClient(ctx, ctx.apiKey, ctx.model, ctx.aiEffort)
            val ai = llm.summarize(article, candidates, ctx.aiEli5, ctx.aiDiagram)
            store.applyAiRewrite(note.id, ai.html, ai.plainText, ai.category, ai.tags, sig)
            AiQueue.done(ctx, job.noteId)
        } catch (e: AiAuthException) {
            AiQueue.release(ctx, job.noteId)
        } catch (e: AiPermanentException) {
            AiQueue.fail(ctx, job.noteId, e.message.orEmpty())
        } catch (e: AiQuotaException) {
            AiQueue.release(ctx, job.noteId)
        } catch (e: AiRateLimitException) {
            AiQueue.release(ctx, job.noteId)
        } catch (e: CancellationException) {
            AiQueue.release(ctx, job.noteId)
            throw e
        } catch (e: Exception) {
            AiQueue.retryLater(ctx, job.noteId, e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        private const val UNIQUE = "ai_queue"
        private const val UNIQUE_WAKE = "ai_queue_wake"
        private const val RUN_BUDGET_MS = 180_000L
        private const val GAP_MS = 1200L

        private fun msUntilTomorrow(): Long {
            val cal = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 5)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return (cal.timeInMillis - System.currentTimeMillis()).coerceAtLeast(60_000L)
        }

        fun signature(ctx: Context): String =
            "${ctx.model}|${ctx.aiEffort}|e${if (ctx.aiEli5) 1 else 0}|d${if (ctx.aiDiagram) 1 else 0}|v${LlmClient.PROMPT_VERSION}"

        private fun constraints(): Constraints =
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(ctx: Context, delayMs: Long, selfId: UUID? = null) {
            val wm = WorkManager.getInstance(ctx)
            val infos = runCatching { wm.getWorkInfosForUniqueWork(UNIQUE_WAKE).get() }.getOrNull().orEmpty()
            if (infos.any { it.state == WorkInfo.State.RUNNING && it.id != selfId }) return
            val req = OneTimeWorkRequestBuilder<AiQueueWorker>()
                .setConstraints(constraints())
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            wm.enqueueUniqueWork(UNIQUE_WAKE, ExistingWorkPolicy.REPLACE, req)
        }

        fun enqueue(ctx: Context, noteId: String, priority: Int) {
            AiQueue.enqueue(ctx, noteId, priority)
            kick(ctx)
        }

        fun kick(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<AiQueueWorker>()
                .setConstraints(constraints())
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }
    }
}
