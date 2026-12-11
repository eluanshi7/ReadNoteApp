package com.readnote.app.blog

import android.content.Context
import com.readnote.app.R
import com.readnote.app.data.Settings.blogToken
import com.readnote.app.data.Settings.siteUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class BlogApi(baseUrl: String, private val token: String) {

    private val base = baseUrl.trimEnd('/')
    val configured: Boolean get() = base.isNotBlank()
    val canWrite: Boolean get() = base.isNotBlank() && token.isNotBlank()

    fun absoluteUrl(path: String): String =
        if (path.startsWith("http://") || path.startsWith("https://")) path else base + path

    suspend fun health(): JSONObject =
        call(Request.Builder().url("$base/api/health").get().build())

    suspend fun checkAuth() {
        call(authed("$base/api/auth/check").get().build())
    }

    suspend fun list(includeDrafts: Boolean = false): List<BlogPost> {
        val url = "$base/api/posts?limit=200" + if (includeDrafts) "&all=1" else ""
        val builder = if (includeDrafts) authed(url) else Request.Builder().url(url)
        val arr: JSONArray = call(builder.get().build()).optJSONArray("posts") ?: JSONArray()
        return (0 until arr.length()).map { BlogPost.fromJson(arr.getJSONObject(it)) }
    }

    suspend fun get(slug: String): BlogPost =
        BlogPost.fromJson(call(authed("$base/api/posts/$slug").get().build()))

    suspend fun create(draft: BlogDraft): BlogPost =
        BlogPost.fromJson(call(authed("$base/api/posts").post(toBody(draft.toJson())).build()))

    suspend fun update(slug: String, draft: BlogDraft): BlogPost =
        BlogPost.fromJson(call(authed("$base/api/posts/$slug").put(toBody(draft.toJson())).build()))

    suspend fun setStatus(slug: String, publish: Boolean): BlogPost =
        BlogPost.fromJson(
            call(authed("$base/api/posts/$slug").put(toBody(JSONObject().put("status", if (publish) "published" else "draft"))).build())
        )

    suspend fun delete(slug: String) {
        call(authed("$base/api/posts/$slug").delete().build())
    }

    suspend fun upload(bytes: ByteArray, mime: String): String =
        call(authed("$base/api/uploads").post(bytes.toRequestBody(mime.toMediaType())).build(), uploadClient)
            .optString("url")

    suspend fun render(markdown: String): String =
        call(authed("$base/api/render").post(toBody(JSONObject().put("content", markdown))).build())
            .optString("html")

    suspend fun recommendReading(pick: ReadingPick): JSONObject =
        call(authed("$base/api/reading").post(toBody(pick.toJson())).build())

    private fun authed(url: String): Request.Builder =
        Request.Builder().url(url).header("Authorization", "Bearer $token")

    private fun toBody(json: JSONObject): RequestBody = json.toString().toRequestBody(JSON_TYPE)

    private suspend fun call(req: Request, httpClient: OkHttpClient = client): JSONObject =
        withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()
                        throw BlogException(msg?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}", resp.code)
                    }
                    if (text.isBlank()) JSONObject() else JSONObject(text)
                }
            } catch (e: BlogException) {
                throw e
            } catch (_: SocketTimeoutException) {
                throw BlogException(ERR_TIMEOUT)
            } catch (_: UnknownHostException) {
                throw BlogException(ERR_HOST)
            } catch (_: IOException) {
                throw BlogException(ERR_NETWORK)
            } catch (_: JSONException) {
                throw BlogException("服务器返回的不是博客接口数据，请确认网站地址")
            }
        }

    companion object {
        const val ERR_HOST = "@host"
        const val ERR_TIMEOUT = "@timeout"
        const val ERR_NETWORK = "@network"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        val uploadClient: OkHttpClient by lazy {
            client.newBuilder()
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        }

        fun from(context: Context): BlogApi = BlogApi(context.siteUrl, context.blogToken)

        fun message(context: Context, e: Throwable): String = when {
            e is BlogException && e.message == ERR_HOST -> context.getString(R.string.blog_err_host)
            e is BlogException && e.message == ERR_TIMEOUT -> context.getString(R.string.blog_err_timeout)
            e is BlogException && e.message == ERR_NETWORK -> context.getString(R.string.blog_err_network)
            e is BlogException && e.httpCode == 401 -> context.getString(R.string.blog_err_auth)
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
