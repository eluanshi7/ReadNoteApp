package com.readnote.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.readnote.app.ai.AiQueue
import com.readnote.app.ai.AiQueueWorker
import com.readnote.app.ai.LlmClient
import com.readnote.app.blog.BlogApi
import com.readnote.app.blog.BlogConfigDialog
import com.readnote.app.blog.HtmlToMarkdown
import com.readnote.app.blog.ReadingPickDialog
import com.readnote.app.data.ArticleFetcher
import com.readnote.app.data.FetchedArticle
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.aiDiagram
import com.readnote.app.data.Settings.aiEffort
import com.readnote.app.data.Settings.aiEli5
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.apiKey
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.Settings.keyPaging
import com.readnote.app.data.Settings.model
import com.readnote.app.data.Settings.textZoom
import com.readnote.app.graph.GraphActivity
import kotlinx.coroutines.launch
import java.io.File

class NoteDetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_NOTE_ID = "note_id"
    }

    private lateinit var store: NoteStore
    private lateinit var webView: WebView
    private lateinit var toolbar: MaterialToolbar
    private var note: Note? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        com.readnote.app.ui.Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)

        store = NoteStore(this)
        val id = intent.getStringExtra(EXTRA_NOTE_ID)
        val loaded = id?.let { store.get(it) }
        if (loaded == null) {
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        note = loaded

        toolbar = findViewById(R.id.toolbar)
        toolbar.title = loaded.title
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.inflateMenu(R.menu.menu_detail)
        // 「AI 整理此篇」只对未整理过的普通笔记显示
        toolbar.menu.findItem(R.id.action_ai_rewrite).isVisible =
            !loaded.aiProcessed &&
                loaded.category != NoteStore.NAV_CATEGORY &&
                loaded.category != NoteStore.WEEKLY_CATEGORY
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_text_reader -> {
                    startActivity(
                        Intent(this, TextReaderActivity::class.java)
                            .putExtra(TextReaderActivity.EXTRA_NOTE_ID, loaded.id)
                    )
                    finish()
                    true
                }
                R.id.action_ai_rewrite -> { aiRewrite(); true }
                R.id.action_publish_blog -> { publishAsBlog(); true }
                R.id.action_recommend_reading -> { ReadingPickDialog.show(this, loaded); true }
                R.id.action_font_inc -> { adjustFont(10); true }
                R.id.action_font_dec -> { adjustFont(-10); true }
                R.id.action_related_graph -> {
                    startActivity(
                        Intent(this, GraphActivity::class.java)
                            .putExtra(GraphActivity.EXTRA_CENTER_NOTE_ID, loaded.id)
                    ); true
                }
                R.id.action_open_original -> { openOriginal(); true }
                R.id.action_move_category -> { showMoveCategoryDialog(); true }
                R.id.action_delete -> { confirmDelete(); true }
                else -> false
            }
        }

        webView = findViewById(R.id.webView)
        webView.settings.apply {
            allowFileAccess = true
            allowContentAccess = true
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = this@NoteDetailActivity.textZoom
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                // 墨水屏模式：注入纯黑白样式
                if (einkMode) {
                    view.evaluateJavascript(
                        "document.documentElement.classList.add('eink');", null
                    )
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return when {
                    // 导航目录里的库内跳转
                    url != null && url.startsWith("readnote://note/") -> {
                        val target = url.removePrefix("readnote://note/")
                        startActivity(
                            Intent(this@NoteDetailActivity, NoteDetailActivity::class.java)
                                .putExtra(EXTRA_NOTE_ID, target)
                        )
                        true
                    }
                    // 笔记内的外部链接交给浏览器，本地图片等资源正常加载
                    url != null && (url.startsWith("http://") || url.startsWith("https://")) -> {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        true
                    }
                    else -> false
                }
            }
        }
        val file = File(store.noteDir(loaded), "note.html")
        webView.loadUrl(Uri.fromFile(file).toString())
    }

    // ---------- AI 整理此篇（原文 → AI 阅读笔记） ----------

    private fun aiRewrite() {
        val current = note ?: return
        if (!aiEnabled) {
            Toast.makeText(this, R.string.detail_ai_disabled, Toast.LENGTH_LONG).show()
            return
        }
        val key = apiKey
        if (key.isBlank()) {
            Toast.makeText(this, R.string.detail_ai_no_key, Toast.LENGTH_LONG).show()
            return
        }
        val bar = ProgressBar(this).apply {
            val p = (resources.displayMetrics.density * 24).toInt()
            setPadding(p, p, p, p)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.detail_ai_working)
            .setView(bar)
            .setCancelable(false)
            .create()
        dialog.show()

        lifecycleScope.launch {
            try {
                val article = loadArticleForRewrite(current)
                val candidates = store.categories().filter {
                    it != NoteStore.DEFAULT_CATEGORY &&
                        it != NoteStore.NAV_CATEGORY &&
                        it != NoteStore.WEEKLY_CATEGORY
                }
                val ai = LlmClient(this@NoteDetailActivity, key, model, aiEffort)
                    .summarize(article, candidates, aiEli5, aiDiagram)
                store.applyAiRewrite(
                    current.id, ai.html, ai.plainText, ai.category, ai.tags,
                    AiQueueWorker.signature(this@NoteDetailActivity),
                )
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    AiQueue.forget(this@NoteDetailActivity, current.id)
                }
                dialog.dismiss()

                note = store.get(current.id)
                toolbar.menu.findItem(R.id.action_ai_rewrite).isVisible = false
                webView.reload()
                Toast.makeText(
                    this@NoteDetailActivity, R.string.detail_ai_success, Toast.LENGTH_SHORT
                ).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                dialog.dismiss()
                throw e
            } catch (e: Exception) {
                dialog.dismiss()
                Toast.makeText(
                    this@NoteDetailActivity,
                    getString(R.string.detail_ai_failed, e.message ?: ""),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    /** 优先用本地保存的原文全文；太短则回退到原文链接重新抓取。 */
    private suspend fun loadArticleForRewrite(current: Note): FetchedArticle {
        val localText = store.readPlainText(current)
        if (localText.length >= 500) {
            return FetchedArticle(
                url = current.url,
                title = current.title,
                account = current.account,
                publishTime = current.publishTime,
                contentHtml = "",
                plainText = localText,
                images = emptyList(),
            )
        }
        val wxUrl = current.url.takeIf { it.startsWith("http") && !it.contains("feishu") }
            ?: run {
                val html = File(store.noteDir(current), "note.html")
                    .takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
                NoteStore.extractWechatUrl(html)
            }
            ?: throw Exception(getString(R.string.detail_ai_no_source))
        return ArticleFetcher().fetch(wxUrl)
    }

    /** 字号调节（70%–200%），持久化保存。 */
    private fun adjustFont(delta: Int) {
        val v = (textZoom + delta).coerceIn(70, 200)
        textZoom = v
        webView.settings.textZoom = v
    }

    /** 按键翻页：音量键 / 阅读器翻页键 / 方向键整屏翻页（墨水屏模式恒生效）。 */
    private fun isPagingKey(keyCode: Int): Boolean = when (keyCode) {
        android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
        android.view.KeyEvent.KEYCODE_VOLUME_UP,
        android.view.KeyEvent.KEYCODE_PAGE_DOWN,
        android.view.KeyEvent.KEYCODE_PAGE_UP,
        android.view.KeyEvent.KEYCODE_DPAD_DOWN,
        android.view.KeyEvent.KEYCODE_DPAD_UP,
        -> true
        else -> false
    }

    private fun pagingEnabled(): Boolean = einkMode || keyPaging

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (pagingEnabled() && isPagingKey(keyCode)) {
            // 92% 屏高滚动：页间保留衔接，避免内容被拦腰截断后接不上
            val step = (webView.height * 0.92f).toInt()
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
                android.view.KeyEvent.KEYCODE_PAGE_DOWN,
                android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                -> webView.scrollBy(0, step)
                else -> webView.scrollBy(0, -step)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        // 抬起事件也消费掉，避免系统音量条被触发
        if (pagingEnabled() && isPagingKey(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun publishAsBlog() {
        val current = note ?: return
        if (!BlogApi.from(this).canWrite) {
            Toast.makeText(this, R.string.blog_need_config, Toast.LENGTH_LONG).show()
            BlogConfigDialog.show(this)
            return
        }
        lifecycleScope.launch {
            val markdown = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val htmlFile = File(store.noteDir(current), "note.html").takeIf { it.isFile }
                val text = HtmlToMarkdown.fromNoteHtml(htmlFile?.readText(Charsets.UTF_8).orEmpty())
                    .ifBlank { store.readPlainText(current) }
                val source = current.url.takeIf { it.startsWith("http") }?.let { url ->
                    "\n\n---\n\n> ${getString(R.string.detail_publish_blog_source)}：" +
                        "[${current.title.replace("]", "\\]")}]($url)"
                }.orEmpty()
                text + source
            }
            startActivity(
                Intent(this@NoteDetailActivity, BlogEditorActivity::class.java)
                    .putExtra(BlogEditorActivity.EXTRA_PREFILL_TITLE, current.title)
                    .putExtra(BlogEditorActivity.EXTRA_PREFILL_CONTENT, markdown)
                    .putExtra(BlogEditorActivity.EXTRA_PREFILL_TAGS, current.tags.joinToString(", "))
                    .putExtra(BlogEditorActivity.EXTRA_PREFILL_KEY, current.id)
            )
        }
    }

    private fun openOriginal() {
        val url = note?.url ?: return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun showMoveCategoryDialog() {
        val current = note ?: return
        val categories = store.categories().toTypedArray()
        val checked = categories.indexOf(current.category).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.detail_move_category)
            .setSingleChoiceItems(categories, checked) { dialog, which ->
                store.moveNote(current.id, categories[which])
                note = store.get(current.id)
                dialog.dismiss()
            }
            .show()
    }

    private fun confirmDelete() {
        val current = note ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.detail_delete)
            .setMessage(R.string.detail_delete_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                store.deleteNote(current.id)
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
