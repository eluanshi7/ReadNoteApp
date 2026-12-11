package com.readnote.app.ai

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
import java.util.concurrent.TimeUnit

/**
 * 自动补漏：每 6 小时扫描「只有原文、AI 整理失败」的笔记，送入 [AiQueue] 静默重试。
 */
class RetryRawNotesWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!ctx.aiEnabled || ctx.apiKey.isBlank()) return Result.success()
        val store = NoteStore(ctx)
        val rawNotes = store.all().filter {
            !it.aiProcessed && it.pending == 0 &&
                it.id != NoteStore.NAV_NOTE_ID &&
                it.category != NoteStore.NAV_CATEGORY &&
                it.category != NoteStore.WEEKLY_CATEGORY
        }.sortedBy { it.savedAt }

        var added = 0
        for (note in rawNotes) {
            if (added >= MAX_PER_RUN) break
            if (store.readPlainText(note).length < 300) continue
            if (AiQueue.enqueue(ctx, note.id, AiQueue.P_BACKFILL, force = false)) added++
        }
        if (added > 0 || AiQueue.stats(ctx).waiting > 0) AiQueueWorker.kick(ctx)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "retry_raw_notes"
        private const val MAX_PER_RUN = 20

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
