package com.readnote.app.sync

import android.content.Context
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * 局域网同步客户端（墨水屏端）：连接手机 SyncServer，增量拉取笔记。
 * 同步为单向（手机 → 本机）：以手机为准新增/更新/删除。
 */
class SyncClient(context: Context) {

    data class SyncStats(
        val added: Int = 0,
        val updated: Int = 0,
        val deleted: Int = 0,
        val failed: Int = 0,
    )

    private val store = NoteStore(context)
    private val syncedIdsFile = File(context.filesDir, "sync/synced_ids.json")

    /** ping/manifest 用短超时，连不上时快速报错。 */
    private val httpQuick = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /** export 批量下载用长超时。 */
    private val httpBulk = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    /**
     * 执行一次同步。[onProgress] 在后台线程被调用，调用方需自行切主线程。
     */
    suspend fun sync(
        host: String,
        code: String,
        onProgress: (String) -> Unit,
    ): Result<SyncStats> = withContext(Dispatchers.IO) {
        try {
            val base = "http://$host:${SyncServer.PORT}"

            onProgress("正在连接手机…")
            val ping = JSONObject(get("$base/api/ping?token=$code"))
            if (!ping.optBoolean("ok")) error("手机端响应异常")

            onProgress("正在获取笔记清单…")
            val manifest = JSONObject(get("$base/api/manifest?token=$code"))
            val remoteCats = manifest.optJSONArray("categories")?.let { a ->
                (0 until a.length()).map { a.getString(it) }
            } ?: emptyList()
            val remoteNotes = LinkedHashMap<String, Long>()
            manifest.optJSONArray("notes")?.let { a ->
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    remoteNotes[o.getString("id")] = o.optLong("updatedAt", 0L)
                }
            }

            // 对比：本地没有，或服务端 updatedAt 更新 → 需要拉取
            val local = store.all().associateBy { it.id }
            val toFetch = remoteNotes.entries
                .filter { (id, upd) ->
                    val l = local[id]
                    l == null || l.updatedAt < upd
                }
                .map { it.key }

            var added = 0
            var updated = 0
            var failed = 0
            var done = 0

            toFetch.chunked(BATCH_SIZE).forEach { batch ->
                onProgress("正在同步笔记… $done/${toFetch.size}")
                try {
                    val bytes = getBytes(
                        "$base/api/export?token=$code&ids=${batch.joinToString(",")}"
                    )
                    val (noteJsons, filesByNote) = unzip(bytes)
                    noteJsons.forEach { noteJson ->
                        try {
                            val note = Note.fromJson(noteJson)
                            val files = filesByNote[note.id] ?: mutableMapOf()
                            val htmlBytes = files.remove("note.html")
                            val textBytes = files.remove("content.txt")
                            if (htmlBytes == null) {
                                failed++
                            } else {
                                val existed = local.containsKey(note.id)
                                store.upsertSyncedNote(
                                    note,
                                    String(htmlBytes, Charsets.UTF_8),
                                    textBytes?.let { String(it, Charsets.UTF_8) } ?: "",
                                    files,
                                )
                                if (existed) updated++ else added++
                            }
                        } catch (_: Exception) {
                            failed++
                        }
                        done++
                    }
                } catch (_: Exception) {
                    failed += batch.size
                    done += batch.size
                }
            }

            // 删除：上次同步过、但服务端已没有的笔记
            val oldSynced = readSyncedIds()
            var deleted = 0
            oldSynced.forEach { id ->
                if (id !in remoteNotes && local.containsKey(id)) {
                    if (store.deleteNote(id)) deleted++
                }
            }

            // 分类顺序以手机为准
            if (remoteCats.isNotEmpty()) store.reorderCategories(remoteCats)

            writeSyncedIds(remoteNotes.keys)
            Result.success(SyncStats(added, updated, deleted, failed))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun get(url: String): String {
        httpQuick.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
            if (resp.code == 403) error("配对码错误（403）")
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string() ?: error("空响应")
        }
    }

    private fun getBytes(url: String): ByteArray {
        httpBulk.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
            if (resp.code == 403) error("配对码错误（403）")
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.bytes() ?: error("空响应")
        }
    }

    /** 解出 index.json 中的笔记元数据 + 每篇笔记的文件（note.html / content.txt / 图片）。 */
    private fun unzip(
        bytes: ByteArray,
    ): Pair<List<JSONObject>, Map<String, MutableMap<String, ByteArray>>> {
        val noteJsons = mutableListOf<JSONObject>()
        val filesByNote = mutableMapOf<String, MutableMap<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                val data = zip.readBytes()
                if (name == "index.json") {
                    val root = JSONObject(String(data, Charsets.UTF_8))
                    root.optJSONArray("notes")?.let { a ->
                        for (i in 0 until a.length()) noteJsons += a.getJSONObject(i)
                    }
                } else {
                    val slash = name.indexOf('/')
                    if (slash > 0 && slash < name.length - 1) {
                        val id = name.substring(0, slash)
                        val fname = name.substring(slash + 1)
                        filesByNote.getOrPut(id) { mutableMapOf() }[fname] = data
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return noteJsons to filesByNote
    }

    private fun readSyncedIds(): Set<String> {
        if (!syncedIdsFile.isFile) return emptySet()
        return runCatching {
            val a = JSONArray(syncedIdsFile.readText(Charsets.UTF_8))
            (0 until a.length()).map { a.getString(it) }.toSet()
        }.getOrDefault(emptySet())
    }

    private fun writeSyncedIds(ids: Set<String>) {
        syncedIdsFile.parentFile?.mkdirs()
        syncedIdsFile.writeText(JSONArray(ids.toList()).toString(), Charsets.UTF_8)
    }

    companion object {
        private const val BATCH_SIZE = 50
    }
}
