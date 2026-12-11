package com.readnote.app.ai

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey

/**
 * 批量刷新所有笔记：按当前 AI 设置筛选需要重新生成的笔记，统一送入 [AiQueue] 处理。
 */
class RefreshAllWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!ctx.aiEnabled) {
            return Result.failure(Data.Builder().putString(KEY_ERROR, "AI 整理已关闭，请在设置中开启").build())
        }
        if (ctx.apiKey.isBlank()) {
            return Result.failure(Data.Builder().putString(KEY_ERROR, "请先在设置中填入 API Key").build())
        }
        val store = NoteStore(ctx)
        val sig = AiQueueWorker.signature(ctx)
        val notes = store.all().filter {
            it.pending == 0 &&
                it.id != NoteStore.NAV_NOTE_ID &&
                it.category != NoteStore.NAV_CATEGORY &&
                it.category != NoteStore.WEEKLY_CATEGORY
        }
        var queued = 0
        var upToDate = 0
        notes.forEach { note ->
            if (note.aiProcessed && (note.aiSig == sig || note.aiSig.isEmpty())) {
                upToDate++
            } else if (AiQueue.enqueue(ctx, note.id, AiQueue.P_REFRESH, force = true)) {
                queued++
            } else {
                upToDate++
            }
        }
        if (queued > 0) AiQueueWorker.kick(ctx)
        return Result.success(
            Data.Builder()
                .putInt(KEY_DONE, queued)
                .putInt(KEY_TOTAL, notes.size)
                .putInt(KEY_FAILED, upToDate)
                .build()
        )
    }

    companion object {
        const val UNIQUE_NAME = "refresh_all_batch"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_FAILED = "failed"
        const val KEY_TITLE = "title"
        const val KEY_ERROR = "error"

        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<RefreshAllWorker>().build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, req)
        }
    }
}
