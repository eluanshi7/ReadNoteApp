package com.readnote.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.readnote.app.blog.BlogApi
import com.readnote.app.blog.BlogDraft
import com.readnote.app.blog.BlogPost
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.Settings.siteUrl
import com.readnote.app.ui.Eink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BlogEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SLUG = "slug"
        const val EXTRA_PREFILL_KEY = "prefill_key"
        const val EXTRA_PREFILL_TITLE = "prefill_title"
        const val EXTRA_PREFILL_CONTENT = "prefill_content"
        const val EXTRA_PREFILL_TAGS = "prefill_tags"
        private const val DRAFT_PREFS = "blog_drafts"
        private const val MAX_IMAGE_BYTES = 2_500_000
        private const val MAX_IMAGE_EDGE = 2048
    }

    private lateinit var api: BlogApi
    private lateinit var toolbar: MaterialToolbar
    private lateinit var progress: LinearProgressIndicator
    private lateinit var title: EditText
    private lateinit var tags: EditText
    private lateinit var summary: EditText
    private lateinit var content: EditText
    private lateinit var publish: MaterialSwitch
    private lateinit var slugLabel: TextView
    private lateinit var status: TextView

    private var post: BlogPost? = null
    private var syncedDraft: BlogDraft? = null
    private var draftKey = "new"
    private var autosaveJob: Job? = null
    private var suppressWatcher = false
    private var saving = false

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) uploadImage(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_blog_editor)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        api = BlogApi.from(this)

        toolbar = findViewById(R.id.toolbar)
        progress = findViewById(R.id.editorProgress)
        title = findViewById(R.id.editTitle)
        tags = findViewById(R.id.editTags)
        summary = findViewById(R.id.editSummary)
        content = findViewById(R.id.editContent)
        publish = findViewById(R.id.switchPublish)
        slugLabel = findViewById(R.id.slugLabel)
        status = findViewById(R.id.editorStatus)

        toolbar.inflateMenu(R.menu.menu_blog_editor)
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.editor_copy_link -> copyLink()
                R.id.editor_delete -> confirmDelete()
                R.id.editor_image -> pickImage.launch("image/*")
                R.id.editor_md_help -> showMarkdownHelp()
                R.id.editor_open -> openInBrowser()
                R.id.editor_preview -> preview()
                R.id.editor_save -> save(false)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        buildMarkdownToolbar()

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!suppressWatcher) scheduleAutosave()
            }
        }
        listOf(title, tags, summary, content).forEach { it.addTextChangedListener(watcher) }
        publish.setOnCheckedChangeListener { _, _ ->
            updateSaveTitle()
            if (!suppressWatcher) scheduleAutosave()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmExit()
        })

        val slug = intent.getStringExtra(EXTRA_SLUG)
        if (slug != null) {
            draftKey = "post:$slug"
            loadPost(slug)
        } else {
            draftKey = intent.getStringExtra(EXTRA_PREFILL_KEY)?.let { "new:$it" } ?: "new"
            toolbar.setTitle(R.string.blog_editor_new)
            val prefill = BlogDraft(
                title = intent.getStringExtra(EXTRA_PREFILL_TITLE).orEmpty(),
                content = intent.getStringExtra(EXTRA_PREFILL_CONTENT).orEmpty(),
                summary = "",
                tags = intent.getStringExtra(EXTRA_PREFILL_TAGS).orEmpty(),
                publish = true,
            )
            fill(readLocalDraft()?.first ?: prefill)
            updateMeta()
        }
    }

    private fun loadPost(slug: String) {
        toolbar.setTitle(R.string.blog_editor_edit)
        setBusy(true, getString(R.string.blog_loading))
        lifecycleScope.launch {
            try {
                val loaded = api.get(slug)
                post = loaded
                val serverDraft = BlogDraft.fromPost(loaded)
                syncedDraft = serverDraft
                fill(serverDraft)
                updateMeta()
                val local = readLocalDraft()
                if (local != null && local.first != serverDraft) {
                    AlertDialog.Builder(this@BlogEditorActivity)
                        .setTitle(R.string.blog_restore_title)
                        .setMessage(getString(R.string.blog_restore_msg, local.second))
                        .setPositiveButton(R.string.blog_restore_yes) { _, _ ->
                            fill(local.first)
                            updateMeta()
                        }
                        .setNegativeButton(R.string.blog_restore_no) { _, _ -> clearLocalDraft() }
                        .show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                readLocalDraft()?.let { fill(it.first) }
                toast(getString(R.string.blog_load_failed, BlogApi.message(this@BlogEditorActivity, e)))
                updateMeta()
            } finally {
                setBusy(false, null)
            }
        }
    }

    fun fill(d: BlogDraft) {
        suppressWatcher = true
        title.setText(d.title)
        tags.setText(d.tags)
        summary.setText(d.summary)
        content.setText(d.content)
        publish.isChecked = d.publish
        suppressWatcher = false
        updateSaveTitle()
        updateStatus()
    }

    fun current(): BlogDraft = BlogDraft(
        title = title.text.toString(),
        content = content.text.toString(),
        summary = summary.text.toString(),
        tags = tags.text.toString(),
        publish = publish.isChecked,
    )


    private fun isDirty(): Boolean {
        val cur = current()
        val base = syncedDraft
        return if (base == null) cur.title.isNotBlank() || cur.content.isNotBlank() else cur != base
    }

    fun updateMeta() {
        slugLabel.text = post?.let { getString(R.string.blog_slug_fmt, it.slug) } ?: getString(R.string.blog_slug_new)
        toolbar.menu.findItem(R.id.editor_delete)?.isVisible = post != null
        val published = post?.isDraft == false
        toolbar.menu.findItem(R.id.editor_open)?.isVisible = published
        toolbar.menu.findItem(R.id.editor_copy_link)?.isVisible = published
        updateSaveTitle()
    }

    private fun updateSaveTitle() {
        toolbar.menu.findItem(R.id.editor_save)?.setTitle(
            if (publish.isChecked && post?.isDraft != false) R.string.blog_publish else R.string.blog_save
        )
    }

    private fun updateStatus(localSavedAt: String? = null, syncedAt: String? = null) {
        val chars = content.text.count { !it.isWhitespace() }
        status.text = when {
            syncedAt != null -> getString(R.string.blog_status_saved_fmt, chars, syncedAt)
            localSavedAt != null -> getString(R.string.blog_status_local_fmt, chars, localSavedAt)
            else -> getString(R.string.blog_status_fmt, chars)
        }
    }

    fun setBusy(busy: Boolean, msg: String?) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        if (msg != null) status.text = msg
        toolbar.menu.findItem(R.id.editor_save)?.isEnabled = !busy
    }

    fun scheduleAutosave() {
        autosaveJob?.cancel()
        autosaveJob = lifecycleScope.launch {
            delay(800L)
            writeLocalDraft()
        }
    }

    fun writeLocalDraft() {
        if (!isDirty()) {
            clearLocalDraft()
            updateStatus()
        } else {
            val now = nowText()
            getSharedPreferences(DRAFT_PREFS, MODE_PRIVATE).edit()
                .putString(draftKey, current().toStorageJson().put("saved_at", now).toString())
                .apply()
            updateStatus(localSavedAt = now)
        }
    }

    fun readLocalDraft(): Pair<BlogDraft, String>? {
        val raw = getSharedPreferences(DRAFT_PREFS, MODE_PRIVATE).getString(draftKey, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            BlogDraft.fromStorageJson(o) to o.optString("saved_at")
        }.getOrNull()
    }

    fun clearLocalDraft() {
        getSharedPreferences(DRAFT_PREFS, MODE_PRIVATE).edit().remove(draftKey).apply()
    }

    private fun nowText(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    override fun onPause() {
        super.onPause()
        autosaveJob?.cancel()
        writeLocalDraft()
    }

    fun save(exitAfter: Boolean) {
        if (saving) return
        val draft = current()
        if (draft.title.isBlank()) {
            toast(getString(R.string.blog_need_title))
            title.requestFocus()
            return
        }
        if (!api.canWrite) {
            toast(getString(R.string.blog_need_config))
            return
        }
        saving = true
        setBusy(true, getString(R.string.blog_saving))
        lifecycleScope.launch {
            try {
                val existing = post
                val saved = if (existing == null) api.create(draft) else api.update(existing.slug, draft)
                clearLocalDraft()
                post = saved
                syncedDraft = draft
                if (existing == null) draftKey = "post:${saved.slug}"
                updateMeta()
                updateStatus(syncedAt = nowText())
                toast(getString(if (saved.isDraft) R.string.blog_draft_ok else R.string.blog_published_ok))
                if (exitAfter) finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                writeLocalDraft()
                toast(getString(R.string.blog_save_failed, BlogApi.message(this@BlogEditorActivity, e)))
            } finally {
                saving = false
                setBusy(false, null)
            }
        }
    }

    private fun confirmExit() {
        if (!isDirty()) {
            clearLocalDraft()
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.blog_unsaved_title)
            .setMessage(R.string.blog_unsaved_msg)
            .setPositiveButton(R.string.blog_unsaved_save) { _, _ -> save(true) }
            .setNegativeButton(R.string.blog_unsaved_discard) { _, _ ->
                autosaveJob?.cancel()
                clearLocalDraft()
                syncedDraft = current()
                finish()
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete() {
        val target = post ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.blog_delete)
            .setMessage(R.string.blog_delete_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    try {
                        api.delete(target.slug)
                        clearLocalDraft()
                        toast(getString(R.string.blog_deleted))
                        finish()
                    } catch (e: Exception) {
                        toast(getString(R.string.blog_save_failed, BlogApi.message(this@BlogEditorActivity, e)))
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun preview() {
        if (!api.canWrite) {
            toast(getString(R.string.blog_need_config))
            return
        }
        setBusy(true, null)
        lifecycleScope.launch {
            try {
                showPreview(api.render(content.text.toString()))
            } catch (e: Exception) {
                toast(getString(R.string.blog_preview_failed, BlogApi.message(this@BlogEditorActivity, e)))
            } finally {
                setBusy(false, null)
                updateStatus()
            }
        }
    }

    fun showPreview(bodyHtml: String) {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val einkAttr = if (einkMode) " class=\"eink\"" else ""
        val tagHtml = tags.text.toString()
            .split(',', '，', ';', '；')
            .map { it.trim().trimStart('#') }
            .filter { it.isNotEmpty() }
            .joinToString("") { "<span class=\"tag\">${esc(it)}</span>" }
        val html = """<!doctype html><html lang="zh-CN"$einkAttr><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <link rel="stylesheet" href="/assets/style.css"></head>
            <body class="blog-body"><main class="wrap blog-main"><article class="post">
            <h1>${esc(title.text.toString())}</h1><div class="meta">$tagHtml</div>
            <div class="prose">$bodyHtml</div></article></main></body></html>"""
        val wv = WebView(this)
        wv.settings.javaScriptEnabled = false
        wv.loadDataWithBaseURL("$siteUrl/", html, "text/html", "utf-8", null)
        val dialog = AlertDialog.Builder(this)
            .setView(wv)
            .setPositiveButton(R.string.ok, null)
            .create()
        dialog.setOnDismissListener { wv.destroy() }
        dialog.show()
        dialog.window?.setLayout(-1, -1)
    }

    private fun uploadImage(uri: Uri) {
        if (!api.canWrite) {
            toast(getString(R.string.blog_need_config))
            return
        }
        setBusy(true, getString(R.string.blog_uploading))
        lifecycleScope.launch {
            try {
                val (bytes, mime) = withContext(Dispatchers.IO) { readImage(uri) }
                val url = api.upload(bytes, mime)
                insertAtCursor("\n![]($url)\n")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(getString(R.string.blog_upload_failed, BlogApi.message(this@BlogEditorActivity, e)))
            } finally {
                setBusy(false, null)
                updateStatus()
            }
        }
    }

    fun readImage(uri: Uri): Pair<ByteArray, String> {
        val type = contentResolver.getType(uri) ?: "image/jpeg"
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("无法读取图片")
        val supported = type in setOf("image/png", "image/jpeg", "image/webp", "image/gif")
        if (type == "image/gif" || (supported && bytes.size <= MAX_IMAGE_BYTES && !tooLarge(bytes))) {
            return bytes to type
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_IMAGE_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw IllegalStateException("不支持的图片格式")
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        return out.toByteArray() to "image/jpeg"
    }

    private fun tooLarge(raw: ByteArray): Boolean {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        return maxOf(opts.outWidth, opts.outHeight) > MAX_IMAGE_EDGE
    }

    private fun buildMarkdownToolbar() {
        val bar = findViewById<LinearLayout>(R.id.mdToolbar)
        val density = resources.displayMetrics.density
        val actions: List<Pair<Int, () -> Unit>> = listOf(
            R.string.blog_md_h to { prefixLine("## ") },
            R.string.blog_md_b to { wrapSelection("**", "**") },
            R.string.blog_md_i to { wrapSelection("*", "*") },
            R.string.blog_md_list to { prefixLine("- ") },
            R.string.blog_md_quote to { prefixLine("> ") },
            R.string.blog_md_code to { wrapSelection("`", "`") },
            R.string.blog_md_link to { wrapSelection("[", "](https://)") },
            R.string.blog_md_img to { pickImage.launch("image/*") },
            R.string.blog_md_hr to { insertAtCursor("\n---\n") },
        )
        actions.forEach { (labelRes, action) ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(labelRes)
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                insetTop = 0
                insetBottom = 0
                val px = (12 * density).toInt()
                setPadding(px, 0, px, 0)
                setOnClickListener {
                    content.requestFocus()
                    action()
                }
            }
            val lp = LinearLayout.LayoutParams(-2, (34 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            }
            bar.addView(btn, lp)
        }
    }

    private fun wrapSelection(before: String, after: String) {
        val start = content.selectionStart.coerceAtLeast(0)
        val end = content.selectionEnd.coerceAtLeast(start)
        val text = content.text ?: return
        text.replace(start, end, before + text.subSequence(start, end).toString() + after)
        content.setSelection(if (start == end) start + before.length else end + before.length + after.length)
    }

    private fun prefixLine(prefix: String) {
        val text = content.text ?: return
        val pos = content.selectionStart.coerceAtLeast(0)
        val lineStart = if (pos != 0) text.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)) + 1 else 0
        text.insert(lineStart, prefix)
        content.setSelection(pos + prefix.length)
    }

    fun insertAtCursor(s: String) {
        val text = content.text ?: return
        val pos = content.selectionStart.takeIf { it >= 0 } ?: text.length
        text.insert(pos, s)
        content.setSelection(pos + s.length)
    }

    private fun showMarkdownHelp() {
        AlertDialog.Builder(this)
            .setTitle(R.string.blog_md_help)
            .setMessage(R.string.blog_md_help_text)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun openInBrowser() {
        val p = post ?: return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(api.absoluteUrl(p.url)))) }
    }

    private fun copyLink() {
        val p = post ?: return
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText(p.title, api.absoluteUrl(p.url)))
        toast(getString(R.string.blog_link_copied))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
