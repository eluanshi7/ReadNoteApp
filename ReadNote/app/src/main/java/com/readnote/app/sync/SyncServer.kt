package com.readnote.app.sync

import android.content.Context
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.syncPairCode
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 局域网同步服务器（手机端）：墨水屏输入 IP + 配对码后拉取笔记。
 *
 *  GET /api/ping?token=           连通性与配对码校验
 *  GET /api/manifest?token=       分类顺序 + 笔记 id/updatedAt 清单
 *  GET /api/export?token=&ids=    指定 id 的笔记打包 zip（index.json + 每篇目录文件）
 *
 * 网页版（浏览器打开 http://手机IP:8765）：
 *  GET /                          网页版界面（无需配对码，页面内输入）
 *  GET /api/notes?token=          全量笔记列表 JSON（含分类、标签、缩略图）
 *  GET /api/note?token=&id=       单篇笔记 HTML（图片地址已改写为可访问形式）
 *  GET /api/img?token=&id=&name=  笔记目录内的图片
 *  GET /api/search?token=&q=      搜索（&category= &exact=1/0）
 */
class SyncServer private constructor(context: Context) : NanoHTTPD(PORT) {

    private val appContext = context.applicationContext
    private val store = NoteStore(appContext)

    override fun serve(session: IHTTPSession): Response {
        val params = session.parms
        // 网页版界面本身不需要配对码（在页面里输入后调 API 时校验）
        if (session.uri == "/" || session.uri == "/index.html") return webIndex()
        if (params["token"].orEmpty() != appContext.syncPairCode) {
            return json(Response.Status.FORBIDDEN, "{\"error\":\"bad token\"}")
        }
        return try {
            when (session.uri) {
                "/api/ping" -> json(Response.Status.OK, "{\"ok\":true,\"version\":1}")
                "/api/manifest" -> manifest()
                "/api/export" -> export(params["ids"].orEmpty())
                "/api/notes" -> notes()
                "/api/note" -> noteHtml(params)
                "/api/img" -> image(params)
                "/api/search" -> search(params)
                else -> json(Response.Status.NOT_FOUND, "{\"error\":\"not found\"}")
            }
        } catch (e: Exception) {
            json(Response.Status.INTERNAL_ERROR, "{\"error\":\"sync error\"}")
        }
    }

    // ---------- 网页版 ----------

    private fun webIndex(): Response {
        val body = runCatching {
            appContext.assets.open("webui/index.html").use {
                it.readBytes().toString(Charsets.UTF_8)
            }
        }.getOrElse { "<html><body>web ui missing</body></html>" }
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", body)
    }

    private fun notes(): Response {
        val list = store.all().filter {
            it.pending == 0 &&
                it.id != NoteStore.NAV_NOTE_ID &&
                it.category != NoteStore.NAV_CATEGORY
        }
        val categories = store.categories().filter { it != NoteStore.NAV_CATEGORY }
        return json(Response.Status.OK, notesJson(list, categories))
    }

    private fun noteHtml(params: Map<String, String>): Response {
        val id = params["id"].orEmpty()
        val token = params["token"].orEmpty()
        val note = store.get(id) ?: return json(Response.Status.NOT_FOUND, "{\"error\":\"no note\"}")
        val f = java.io.File(store.noteDir(note), "note.html")
        if (!f.isFile) return json(Response.Status.NOT_FOUND, "{\"error\":\"no html\"}")
        var html = f.readText(Charsets.UTF_8)
        // 把笔记里的相对图片地址改写成网页版可访问的接口地址
        html = html.replace(Regex("(src|data-src)=\"(?!https?://|/|data:)([^\"]+)\"")) { m ->
            val name = java.net.URLEncoder.encode(m.groupValues[2], "UTF-8")
            "${m.groupValues[1]}=\"/api/img?token=$token&id=$id&name=$name\""
        }
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
    }

    private fun image(params: Map<String, String>): Response {
        val id = params["id"].orEmpty()
        val name = params["name"].orEmpty()
        // 防目录穿越
        if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            return json(Response.Status.BAD_REQUEST, "{\"error\":\"bad name\"}")
        }
        val note = store.get(id) ?: return json(Response.Status.NOT_FOUND, "{\"error\":\"no note\"}")
        val f = java.io.File(store.noteDir(note), name)
        if (!f.isFile) return json(Response.Status.NOT_FOUND, "{\"error\":\"no file\"}")
        val mime = when (f.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            else -> "application/octet-stream"
        }
        return newFixedLengthResponse(
            Response.Status.OK, mime,
            f.inputStream(), f.length(),
        )
    }

    private fun search(params: Map<String, String>): Response {
        val q = params["q"].orEmpty()
        if (q.isBlank()) return notes()
        val category = params["category"]?.takeIf { it.isNotBlank() }
        val exact = params["exact"] != "0"
        val list = kotlinx.coroutines.runBlocking {
            store.search(q, category, exact)
        }.filter {
            it.pending == 0 &&
                it.id != NoteStore.NAV_NOTE_ID &&
                it.category != NoteStore.NAV_CATEGORY
        }
        val categories = store.categories().filter { it != NoteStore.NAV_CATEGORY }
        return json(Response.Status.OK, notesJson(list, categories))
    }

    private fun notesJson(list: List<com.readnote.app.data.Note>, categories: List<String>): String {
        val arr = JSONArray()
        list.forEach { n ->
            arr.put(JSONObject()
                .put("id", n.id)
                .put("title", n.title)
                .put("account", n.account)
                .put("publishTime", n.publishTime)
                .put("category", n.category)
                .put("snippet", n.snippet)
                .put("eli5", eli5Of(n))
                .put("tags", JSONArray(n.tags))
                .put("thumb", n.thumb)
                .put("savedAt", n.savedAt)
                .put("updatedAt", n.updatedAt)
                .put("imageCount", n.imageCount)
                .put("aiProcessed", n.aiProcessed))
        }
        return JSONObject()
            .put("version", 1)
            .put("categories", JSONArray(categories))
            .put("notes", arr)
            .toString()
    }


    private fun manifest(): Response {
        val (categories, notes) = store.syncManifest()
        val arr = JSONArray()
        notes.forEach { n ->
            arr.put(JSONObject().put("id", n.id).put("updatedAt", n.updatedAt))
        }
        // 诊断用：排队/处理中的占位笔记数量（不参与同步）
        val pendingCount = store.all().count { it.pending > 0 }
        val body = JSONObject()
            .put("version", 1)
            .put("categories", JSONArray(categories))
            .put("notes", arr)
            .put("pendingCount", pendingCount)
            .toString()
        return json(Response.Status.OK, body)
    }

    private fun export(idsParam: String): Response {
        val wanted = idsParam.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (wanted.isEmpty()) {
            return json(Response.Status.BAD_REQUEST, "{\"error\":\"no ids\"}")
        }
        val (_, notes) = store.syncManifest()
        val selected = notes.filter { it.id in wanted }

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            val index = JSONObject()
                .put("version", 1)
                .put("notes", JSONArray().apply { selected.forEach { put(it.toJson()) } })
                .toString()
            zip.putNextEntry(ZipEntry("index.json"))
            zip.write(index.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            selected.forEach { n ->
                store.noteFiles(n).forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry("${n.id}/$name"))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
        val data = baos.toByteArray()
        return newFixedLengthResponse(
            Response.Status.OK, "application/zip",
            ByteArrayInputStream(data), data.size.toLong(),
        )
    }

    /** 从笔记 HTML 里提取"白话解读"段的纯文本（没有则返回空串）。 */
    private fun eli5Of(note: com.readnote.app.data.Note): String {
        val f = java.io.File(store.noteDir(note), "note.html")
        if (!f.isFile) return ""
        val html = runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
        val m = Regex("<h2>白话解读</h2>\\s*<p>([\\s\\S]*?)</p>").find(html) ?: return ""
        return m.groupValues[1]
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(300)
    }

    private fun json(status: Response.Status, body: String): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body)

    companion object {
        const val PORT = 8765

        @Volatile
        private var instance: SyncServer? = null

        @Synchronized
        fun start(context: Context): Boolean {
            if (instance?.isAlive == true) return true
            instance = null
            return try {
                val s = SyncServer(context.applicationContext)
                s.start(SOCKET_READ_TIMEOUT, false)
                instance = s
                true
            } catch (_: Exception) {
                false
            }
        }

        @Synchronized
        fun stop() {
            instance?.let { runCatching { it.stop() } }
            instance = null
        }

        fun isRunning(): Boolean = instance?.isAlive == true
    }
}
