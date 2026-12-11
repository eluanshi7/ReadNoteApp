package com.readnote.app.graph

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.readnote.app.NoteDetailActivity
import com.readnote.app.R
import com.readnote.app.data.NoteStore

class GraphActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CENTER_NOTE_ID = "center_note_id"
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        com.readnote.app.ui.Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_graph)

        val store = NoteStore(this)
        val centerId = intent.getStringExtra(EXTRA_CENTER_NOTE_ID)
        val center = centerId?.let { store.get(it) }

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.title = if (center == null) getString(R.string.graph_global_title)
        else getString(R.string.graph_related_title)

        val all = store.all().filter {
            it.category != NoteStore.NAV_CATEGORY && it.id != NoteStore.NAV_NOTE_ID &&
                it.pending == 0
        }
        val (nodes, edges) = GraphData.build(all, center)
        val heading = if (center == null) {
            getString(R.string.graph_global_heading, all.size)
        } else {
            getString(R.string.graph_related_heading, center.title)
        }
        val html = GraphHtml.build(nodes, edges, heading)

        val webView = findViewById<WebView>(R.id.webView)
        webView.settings.javaScriptEnabled = true
        webView.isLongClickable = false
        webView.setOnLongClickListener { true }
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun openNote(id: String) {
                startActivity(
                    Intent(this@GraphActivity, NoteDetailActivity::class.java)
                        .putExtra(NoteDetailActivity.EXTRA_NOTE_ID, id)
                )
            }
        }, "AndroidGraph")
        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }
}
