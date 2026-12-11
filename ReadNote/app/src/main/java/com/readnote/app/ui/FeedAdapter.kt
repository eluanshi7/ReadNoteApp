package com.readnote.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.readnote.app.R
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.formatDate

/** 推荐流卡片适配器（ViewPager2 竖滑，杂志封面式整页卡片）。 */
class FeedAdapter(
    private val store: NoteStore,
    private val onClick: (Note) -> Unit,
) : RecyclerView.Adapter<FeedAdapter.VH>() {

    private val items = mutableListOf<Note>()

    fun submit(list: List<Note>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_feed_card, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val note = items[position]
        holder.title.text = note.title
        holder.meta.text = listOf(note.account, note.category, note.savedAt.formatDate())
            .filter { it.isNotBlank() }.joinToString(" · ")
        holder.snippet.text = note.snippet
        holder.tags.text = note.tags.joinToString("  ") { "#$it" }
        holder.tags.visibility = if (note.tags.isEmpty()) View.GONE else View.VISIBLE
        ThumbLoader.load(holder.thumbWrap, holder.thumb, store, note)
        holder.itemView.setOnClickListener { onClick(note) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumbWrap: FrameLayout = v.findViewById(R.id.feedThumbWrap)
        val thumb: ImageView = v.findViewById(R.id.feedThumb)
        val title: TextView = v.findViewById(R.id.feedTitle)
        val meta: TextView = v.findViewById(R.id.feedMeta)
        val snippet: TextView = v.findViewById(R.id.feedSnippet)
        val tags: TextView = v.findViewById(R.id.feedTags)
    }
}
