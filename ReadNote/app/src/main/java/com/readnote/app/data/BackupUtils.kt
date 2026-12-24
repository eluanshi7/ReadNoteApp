package com.readnote.app.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object BackupUtils {

    /** 把整个知识库目录（含 index.json 与每篇笔记的 HTML/图片/全文）打包写入用户选择的位置。 */
    suspend fun exportZip(context: Context, target: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(target)?.use { out ->
                    exportZip(context, out).getOrThrow()
                } ?: error("无法写入目标文件")
            }
        }

    /** 打包写入任意输出流（自动备份等场景复用）。 */
    suspend fun exportZip(context: Context, out: OutputStream): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val root = File(context.filesDir, "notes")
                if (!root.isDirectory) error("知识库为空")
                ZipOutputStream(out.buffered()).use { zip ->
                    zipDir(root, root, zip)
                }
            }
        }

    private fun zipDir(base: File, dir: File, zip: ZipOutputStream) {
        dir.listFiles()?.forEach { file ->
            val entryName = base.toPath().relativize(file.toPath()).toString().replace('\\', '/')
            if (file.isDirectory) {
                zipDir(base, file, zip)
            } else {
                zip.putNextEntry(ZipEntry(entryName))
                BufferedInputStream(FileInputStream(file)).use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}
