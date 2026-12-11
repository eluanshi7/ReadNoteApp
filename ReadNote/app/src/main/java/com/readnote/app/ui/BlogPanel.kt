package com.readnote.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.readnote.app.BlogEditorActivity
import com.readnote.app.R
import com.readnote.app.blog.BlogApi
import com.readnote.app.blog.BlogConfigDialog
import com.readnote.app.blog.BlogPost
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.Settings.siteUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class BlogPanel(
    private val activity: AppCompatActivity,
    root: View,
) {
    private val toolbar: MaterialToolbar = root.findViewById(R.id.blogToolbar)
    private val progress: LinearProgressIndicator = root.findViewById(R.id.blogProgress)
    private val list: RecyclerView = root.findViewById(R.id.blogList)
    private val empty: View = root.findViewById(R.id.blogEmpty)
    private val emptyText: TextView = root.findViewById(R.id.blogEmptyText)
    private val emptyAction: Button = root.findViewById(R.id.blogEmptyAction)
    private val fab: ExtendedFloatingActionButton = root.findViewById(R.id.fabNewPost)

    private val adapter = BlogPostAdapter(
        onClick = { post ->
            if (BlogApi.from(activity).canWrite) {
                openEditor(post.slug)
            } else {
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BlogApi.from(activity).absoluteUrl(post.url))))
                }
            }
        },
        onLongClick = { post -> showActions(post) },
    )
    private var loadJob: Job? = null

    init {
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        if (activity.einkMode) list.itemAnimator = null
        toolbar.inflateMenu(R.menu.menu_blog)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.blog_open_site -> {
                    val url = activity.siteUrl
                    if (url.isBlank()) configure()
                    else runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$url/blog"))) }
                    true
                }
                R.id.blog_refresh -> {
                    refresh()
                    true
                }
                R.id.blog_settings -> {
                    configure()
                    true
                }
                else -> false
            }
        }
        fab.setOnClickListener {
            if (BlogApi.from(activity).canWrite) openEditor(null) else configure()
        }
    }

    fun onShown() {
        refresh()
    }

    fun refresh() {
        val api = BlogApi.from(activity)
        val host = activity.siteUrl.removePrefix("https://").removePrefix("http://")
        toolbar.subtitle = host.ifBlank { null }
        if (!api.configured) {
            adapter.submit(emptyList())
            showEmpty(
                activity.getString(R.string.blog_not_configured),
                activity.getString(R.string.blog_configure),
            ) { configure() }
            return
        }
        loadJob?.cancel()
        progress.visibility = View.VISIBLE
        loadJob = activity.lifecycleScope.launch {
            try {
                val posts = api.list(includeDrafts = api.canWrite)
                adapter.submit(posts)
                toolbar.subtitle = activity.getString(R.string.blog_count_fmt, posts.size, host)
                when {
                    !api.canWrite && posts.isNotEmpty() -> empty.visibility = View.GONE
                    !api.canWrite -> showEmpty(
                        activity.getString(R.string.blog_not_configured),
                        activity.getString(R.string.blog_configure),
                    ) { configure() }
                    posts.isNotEmpty() -> empty.visibility = View.GONE
                    else -> showEmpty(
                        activity.getString(R.string.blog_empty),
                        activity.getString(R.string.blog_new_post),
                    ) { openEditor(null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = activity.getString(R.string.blog_load_failed, BlogApi.message(activity, e))
                if (adapter.itemCount == 0) {
                    showEmpty(msg, activity.getString(R.string.retry)) { refresh() }
                } else {
                    toast(msg)
                }
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    fun showEmpty(text: String, action: String, onAction: () -> Unit) {
        empty.visibility = View.VISIBLE
        emptyText.text = text
        emptyAction.text = action
        emptyAction.setOnClickListener { onAction() }
    }

    fun configure() {
        BlogConfigDialog.show(activity) { refresh() }
    }

    fun openEditor(slug: String?) {
        val intent = Intent(activity, BlogEditorActivity::class.java)
        if (slug != null) intent.putExtra(BlogEditorActivity.EXTRA_SLUG, slug)
        activity.startActivity(intent)
    }

    private fun showActions(post: BlogPost) {
        val api = BlogApi.from(activity)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (!post.isDraft) {
            actions += activity.getString(R.string.blog_action_view) to {
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(api.absoluteUrl(post.url)))) }
            }
            actions += activity.getString(R.string.blog_action_share) to {
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "${post.title} ${api.absoluteUrl(post.url)}")
                activity.startActivity(Intent.createChooser(send, post.title))
            }
            actions += activity.getString(R.string.blog_copy_link) to {
                val cm = activity.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText(post.title, api.absoluteUrl(post.url)))
                toast(activity.getString(R.string.blog_link_copied))
            }
            actions += activity.getString(R.string.blog_action_unpublish) to { setStatus(post, false) }
        } else {
            actions += activity.getString(R.string.blog_action_publish) to { setStatus(post, true) }
        }
        actions += activity.getString(R.string.blog_delete) to { confirmDelete(post) }
        AlertDialog.Builder(activity)
            .setTitle(post.title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    private fun setStatus(post: BlogPost, publish: Boolean) {
        progress.visibility = View.VISIBLE
        activity.lifecycleScope.launch {
            try {
                BlogApi.from(activity).setStatus(post.slug, publish)
                toast(activity.getString(if (publish) R.string.blog_published_ok else R.string.blog_draft_ok))
                refresh()
            } catch (e: Exception) {
                progress.visibility = View.GONE
                toast(activity.getString(R.string.blog_save_failed, BlogApi.message(activity, e)))
            }
        }
    }

    private fun confirmDelete(post: BlogPost) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.blog_delete)
            .setMessage(R.string.blog_delete_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                activity.lifecycleScope.launch {
                    try {
                        BlogApi.from(activity).delete(post.slug)
                        toast(activity.getString(R.string.blog_deleted))
                        refresh()
                    } catch (e: Exception) {
                        toast(activity.getString(R.string.blog_save_failed, BlogApi.message(activity, e)))
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    }
}
