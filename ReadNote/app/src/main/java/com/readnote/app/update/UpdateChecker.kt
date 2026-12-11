package com.readnote.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class UpdateException(message: String) : Exception(message)

data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val downloadUrl: String,
    val description: String,
)

class UpdateChecker {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** 查询蒲公英是否有更新；返回 null 表示已是最新。 */
    suspend fun check(apiKey: String, appKey: String, currentVersionCode: Int): UpdateInfo? =
        withContext(Dispatchers.IO) {
            val body = FormBody.Builder()
                .add("_api_key", apiKey)
                .add("appKey", appKey)
                .build()
            val req = Request.Builder()
                .url("https://www.pgyer.com/apiv2/app/check")
                .post(body)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw UpdateException("检查更新失败（HTTP ${resp.code}）")
                val root = JSONObject(resp.body!!.string())
                if (root.optInt("code") != 0) {
                    throw UpdateException(root.optString("message", "检查更新失败"))
                }
                val data = root.getJSONObject("data")
                // buildVersionNo 是上传 APK 的 versionCode；buildBuildVersion 是蒲公英内部序号，不可用
                val remoteCode = data.optString("buildVersionNo", "0").toIntOrNull()
                    ?: data.optString("buildBuildVersion", "0").toIntOrNull()
                    ?: 0
                if (remoteCode <= currentVersionCode) return@withContext null
                UpdateInfo(
                    versionName = data.optString("buildVersion", ""),
                    versionCode = remoteCode,
                    downloadUrl = data.getString("downloadURL"),
                    description = data.optString("buildUpdateDescription", ""),
                )
            }
        }

    suspend fun downloadApk(url: String, target: File, onProgress: (Int) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(url).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext false
                    val body = resp.body ?: return@withContext false
                    val total = body.contentLength()
                    target.parentFile?.mkdirs()
                    body.byteStream().use { input ->
                        target.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var read: Int
                            var downloaded = 0L
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0) onProgress((downloaded * 100 / total).toInt())
                            }
                        }
                    }
                    true
                }
            } catch (e: Exception) {
                false
            }
        }

    companion object {
        fun currentVersionCode(context: Context): Int {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
            else @Suppress("DEPRECATION") info.versionCode
        }

        /** 触发系统安装界面；未授权时先跳转授权页。 */
        fun install(context: Context, apk: File) {
            if (Build.VERSION.SDK_INT >= 26 &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                context.startActivity(
                    Intent(
                        AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
            val uri: Uri = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", apk
            )
            context.startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        }
    }
}
