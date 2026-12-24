package com.readnote.app.weekly

import android.content.Context
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.readnote.app.data.BackupUtils
import com.readnote.app.data.Settings.autoBackupOn
import com.readnote.app.data.Settings.backupFolderUri
import com.readnote.app.data.Settings.backupLastAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 每周自动把全部笔记打包备份到用户选择的文件夹，保留最近 4 份。 */
class AutoBackupWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val uriString = ctx.backupFolderUri
        if (uriString.isBlank()) return Result.success()

        val tree = runCatching { DocumentFile.fromTreeUri(ctx, uriString.toUri()) }.getOrNull()
        if (tree == null || !tree.exists()) {
            ctx.backupFolderUri = ""
            ctx.autoBackupOn = false
            return Result.success()
        }

        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val file = tree.createFile("application/zip", "readnote-backup-$stamp.zip")
            ?: return Result.retry()

        val result = withContext(Dispatchers.IO) {
            runCatching {
                ctx.contentResolver.openOutputStream(file.uri)?.use { out ->
                    BackupUtils.exportZip(ctx, out).getOrThrow()
                } ?: error("无法写入备份文件")
            }
        }
        return result.fold(
            onSuccess = {
                val backups = tree.listFiles()
                    .filter { it.isFile && it.name?.startsWith("readnote-backup-") == true }
                    .sortedBy { it.name }
                backups.dropLast(KEEP).forEach { it.delete() }
                ctx.backupLastAt = System.currentTimeMillis()
                Result.success()
            },
            onFailure = { Result.retry() },
        )
    }

    companion object {
        private const val WORK_NAME = "auto_backup_weekly"
        private const val KEEP = 4

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(7, TimeUnit.DAYS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
