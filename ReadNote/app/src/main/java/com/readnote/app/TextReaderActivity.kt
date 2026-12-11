package com.readnote.app

import android.content.Intent
import android.os.Bundle
import android.text.StaticLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.Settings.keyPaging
import com.readnote.app.data.Settings.textZoom
import com.readnote.app.ui.Eink
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 文本阅读模式：把笔记 HTML 转成结构化纯文本，原生按行精确分页。
 * 专为墨水屏设计：无 WebView、无截行、按键整页翻转、几乎零内存。
 */
class TextReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_NOTE_ID = "note_id"
    }

    private lateinit var store: NoteStore
    private lateinit var textView: TextView
    private lateinit var pageIndicator: TextView
    private lateinit var toolbar: MaterialToolbar
    private var note: Note? = null

    private var fullText = ""
    private var layout: StaticLayout? = null
    private var linesPerPage = 1
    private var currentPage = 0
    private var totalPages = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_text_reader)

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
        toolbar.inflateMenu(R.menu.menu_text_reader)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_font_inc -> { adjustFont(10); true }
                R.id.action_font_dec -> { adjustFont(-10); true }
                R.id.action_web_mode -> {
                    startActivity(
                        Intent(this, NoteDetailActivity::class.java)
                            .putExtra(NoteDetailActivity.EXTRA_NOTE_ID, loaded.id)
                    )
                    finish()
                    true
                }
                else -> false
            }
        }

        textView = findViewById(R.id.readerText)
        pageIndicator = findViewById(R.id.pageIndicator)

        fullText = buildText(loaded)
        applyFont()

        // 布局完成后计算分页
        textView.post { rebuildPages(keepRatio = 0.0) }
    }

    override fun onResume() {
        super.onResume()
        // 字体在别处调整过回来时重排
        applyFont()
        textView.post { rebuildPages(keepRatio = currentRatio()) }
    }

    private fun currentRatio(): Double =
        if (totalPages <= 1) 0.0 else currentPage.toDouble() / (totalPages - 1)

    /** 标题 + 元信息 + 正文纯文本。 */
    private fun buildText(note: Note): String {
        val sb = StringBuilder()
        sb.append(note.title).append("\n")
        val meta = listOf(note.account, note.publishTime, note.category)
            .filter { it.isNotBlank() }.joinToString(" · ")
        if (meta.isNotBlank()) sb.append(meta).append("\n")
        if (note.tags.isNotEmpty()) {
            sb.append(note.tags.joinToString("  ") { "#$it" }).append("\n")
        }
        sb.append("────────────\n\n")

        val file = File(store.noteDir(note), "note.html")
        val html = if (file.isFile) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        } else ""
        val body = extractContent(html)
        sb.append(body.ifBlank { note.snippet })
        return sb.toString()
    }

    /** 从笔记 HTML 的 article.note-content 提取结构化纯文本。 */
    private fun extractContent(html: String): String {
        if (html.isBlank()) return ""
        return runCatching {
            val doc = Jsoup.parse(html)
            val root = doc.selectFirst("article.note-content") ?: doc.body() ?: return ""
            val sb = StringBuilder()
            walk(root, sb)
            // 清理：合并空行、去行尾空格
            sb.toString()
                .replace(Regex("[ \\t]+\n"), "\n")
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()
        }.getOrDefault("")
    }

    private fun walk(el: Element, sb: StringBuilder) {
        for (node in el.childNodes()) {
            when (node) {
                is TextNode -> sb.append(node.text())
                is Element -> when (node.tagName().lowercase()) {
                    "script", "style" -> Unit
                    "br" -> sb.append('\n')
                    "img" -> sb.append("［图］")
                    "h1", "h2", "h3", "h4", "h5", "h6" -> {
                        val t = node.text().trim()
                        if (t.isNotEmpty()) sb.append("\n\n【").append(t).append("】\n\n")
                    }
                    "li" -> {
                        sb.append("· ")
                        walk(node, sb)
                        sb.append('\n')
                    }
                    "p" -> {
                        walk(node, sb)
                        sb.append("\n\n")
                    }
                    "blockquote" -> {
                        sb.append("｜")
                        walk(node, sb)
                        sb.append("\n")
                    }
                    "table" -> {
                        node.select("tr").forEach { tr ->
                            sb.append(
                                tr.select("th,td").joinToString("  ") { it.text().trim() }
                            ).append('\n')
                        }
                        sb.append('\n')
                    }
                    "pre" -> sb.append('\n').append(node.text()).append('\n')
                    "hr" -> sb.append("\n────────────\n")
                    else -> walk(node, sb)
                }
                else -> Unit
            }
        }
    }

    // ---------- 分页 ----------

    private fun applyFont() {
        // textZoom 70~200（百分比）→ 基准 18sp
        textView.textSize = 18f * textZoom / 100f
    }

    private fun rebuildPages(keepRatio: Double) {
        val width = textView.width - textView.paddingLeft - textView.paddingRight
        val height = textView.height - textView.paddingTop - textView.paddingBottom
        if (width <= 0 || height <= 0 || fullText.isEmpty()) {
            textView.post { rebuildPages(keepRatio) }
            return
        }
        val l = StaticLayout.Builder
            .obtain(fullText, 0, fullText.length, textView.paint, width)
            .setLineSpacing(textView.lineSpacingExtra, textView.lineSpacingMultiplier)
            .build()
        layout = l
        val lineHeight = textView.lineHeight
        linesPerPage = max(1, height / lineHeight)
        totalPages = max(1, ceil(l.lineCount.toDouble() / linesPerPage).toInt())
        currentPage = (keepRatio * (totalPages - 1)).toInt().coerceIn(0, totalPages - 1)
        showPage()
    }

    private fun showPage() {
        val l = layout ?: return
        val startLine = currentPage * linesPerPage
        val endLine = min(startLine + linesPerPage, l.lineCount)
        if (startLine >= l.lineCount) return
        val start = l.getLineStart(startLine)
        val end = l.getLineEnd(endLine - 1)
        textView.text = fullText.substring(start, end)
        pageIndicator.text = getString(R.string.reader_page_fmt, currentPage + 1, totalPages)
    }

    private fun nextPage() {
        if (currentPage < totalPages - 1) {
            currentPage++
            showPage()
        }
    }

    private fun prevPage() {
        if (currentPage > 0) {
            currentPage--
            showPage()
        }
    }

    private fun adjustFont(delta: Int) {
        val ratio = currentRatio()
        textZoom = (textZoom + delta).coerceIn(70, 200)
        applyFont()
        textView.post { rebuildPages(keepRatio = ratio) }
    }

    // ---------- 按键翻页 ----------

    private fun isPagingKey(keyCode: Int): Boolean = when (keyCode) {
        android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
        android.view.KeyEvent.KEYCODE_VOLUME_UP,
        android.view.KeyEvent.KEYCODE_PAGE_DOWN,
        android.view.KeyEvent.KEYCODE_PAGE_UP,
        android.view.KeyEvent.KEYCODE_DPAD_DOWN,
        android.view.KeyEvent.KEYCODE_DPAD_UP,
        android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
        android.view.KeyEvent.KEYCODE_DPAD_LEFT,
        -> true
        else -> false
    }

    private fun pagingEnabled(): Boolean = einkMode || keyPaging

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (pagingEnabled() && isPagingKey(keyCode)) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_VOLUME_UP,
                android.view.KeyEvent.KEYCODE_PAGE_UP,
                android.view.KeyEvent.KEYCODE_DPAD_UP,
                android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                -> prevPage()
                else -> nextPage()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (pagingEnabled() && isPagingKey(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    /** 触屏翻页：右半屏下一页，左半屏上一页。 */
    override fun onTouchEvent(event: android.view.MotionEvent?): Boolean {
        if (event?.action == android.view.MotionEvent.ACTION_UP) {
            val x = event.x
            if (x > resources.displayMetrics.widthPixels / 2f) nextPage() else prevPage()
            return true
        }
        return super.onTouchEvent(event)
    }
}
