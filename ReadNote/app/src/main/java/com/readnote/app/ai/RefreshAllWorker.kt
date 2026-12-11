package com.readnote.app.ai

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.data.ArticleFetcher
import com.readnote.app.data.FetchedArticle
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiDiagram
import com.readnote.app.data.Settings.aiEffort
import com.readnote.app.data.Settings.aiEli5
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
import com.readnote.app.data.Settings.model
import java.io.File

/**
 * 批量刷新所有笔记：用当前 AI 设置（白话解读 / 一图看懂框图 / 速度档位）
 * 对每篇笔记重新生成完整 AI 笔记并替换旧内容。
 * 全程串行（AI_MUTEX 单飞），进度通过 WorkManager progress 上报。
 */
class RefreshAllWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!applicationContext.aiEnabled) {
            return Result.failure(Data.Builder().putString(KEY_ERROR, "AI 整理已关闭，请在设置中开启").build())
        }
        val key = applicationContext.apiKey
        if (key.isBlank()) {
            return Result.failure(Data.Builder().putString(KEY_ERROR, "请先在设置中填入 API Key").build())
        }
        val store = NoteStore(applicationContext)
        val llm = LlmClient(key, applicationContext.model, applicationContext.aiEffort)
        val eli5 = applicationContext.aiEli5
        val diagram = applicationContext.aiDiagram
        val candidates = store.categories().filter {
            it != NoteStore.DEFAULT_CATEGORY &&
                it != NoteStore.NAV_CATEGORY &&
                it != NoteStore.WEEKLY_CATEGORY
        }

        val notes = store.all().filter {
            it.pending == 0 &&
                it.id != NoteStore.NAV_NOTE_ID &&
                it.category != NoteStore.NAV_CATEGORY &&
                it.category != NoteStore.WEEKLY_CATEGORY
        }

        val total = notes.size
        var done = 0
        var failed = 0
        notes.forEachIndexed { index, note ->
            setProgressAsync(
                Data.Builder()
                    .putInt(KEY_DONE, index)
                    .putInt(KEY_TOTAL, total)
                    .putString(KEY_TITLE, note.title)
                    .build()
            )
            try {
                val article = loadArticle(store, note)
                val ai = llm.summarize(article, candidates, eli5, diagram)
                if (store.applyAiRewrite(note.id, ai.html, ai.plainText, ai.category, ai.tags)) {
                    done++
                } else failed++
            } catch (e: Exception) {
                failed++
            }
        }
        return Result.success(
            Data.Builder()
                .putInt(KEY_DONE, done)
                .putInt(KEY_TOTAL, total)
                .putInt(KEY_FAILED, failed)
                .build()
        )
    }

    /** 优先用本地保存的原文；本地太短则尝试按微信链接重新抓取。 */
    private suspend fun loadArticle(store: NoteStore, note: Note): FetchedArticle {
        val localText = store.readPlainText(note)
        if (localText.length >= 500) {
            return FetchedArticle(
                url = note.url,
                title = note.title,
                account = note.account,
                publishTime = note.publishTime,
                contentHtml = "",
                plainText = localText,
                images = emptyList(),
            )
        }
        val wxUrl = note.url.takeIf { it.startsWith("http") && !it.contains("feishu") }
            ?: run {
                val html = File(store.noteDir(note), "note.html")
                    .takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
                NoteStore.extractWechatUrl(html)
            }
            ?: throw AiException("找不到原文来源")
        return ArticleFetcher().fetch(wxUrl)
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
