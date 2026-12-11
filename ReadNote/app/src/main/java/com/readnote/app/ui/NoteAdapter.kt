package com.readnote.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.readnote.app.R
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.formatDate

class NoteAdapter(
    private val onClick: (Note) -> Unit,
    private val onLongClick: (Note) -> Unit,
) : ListAdapter<Note, NoteAdapter.VH>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Note>() {
            override fun areItemsTheSame(a: Note, b: Note) = a.id == b.id
            override fun areContentsTheSame(a: Note, b: Note) = a == b
        }
    }

    /** 排队位次：占位笔记 id → 队列中第几位（1 起）。 */
    private var queuePos: Map<String, Int> = emptyMap()

    fun setQueuePositions(map: Map<String, Int>) {
        queuePos = map
        notifyDataSetChanged()
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val thumbCard: View = view.findViewById(R.id.thumbCard)
        val thumb: android.widget.ImageView = view.findViewById(R.id.noteThumb)
        val progress: android.widget.ProgressBar = view.findViewById(R.id.noteProgress)
        val title: TextView = view.findViewById(R.id.noteTitle)
        val snippet: TextView = view.findViewById(R.id.noteSnippet)
        val account: TextView = view.findViewById(R.id.noteAccount)
        val date: TextView = view.findViewById(R.id.noteDate)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_note, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val note = getItem(position)
        val ctx = holder.itemView.context
        val density = ctx.resources.displayMetrics.density
        // 墨水屏模式：卡片纯白、直角、黑描边、无阴影；标题下方信息转黑色
        val card = holder.itemView as com.google.android.material.card.MaterialCardView
        if (ctx.einkMode) {
            card.setCardBackgroundColor(android.graphics.Color.WHITE)
            card.cardElevation = 0f
            card.radius = 0f
            card.strokeColor = android.graphics.Color.BLACK
            card.strokeWidth = density.toInt().coerceAtLeast(1)
            holder.account.setTextColor(android.graphics.Color.BLACK)
        } else {
            card.setCardBackgroundColor(ctx.getColor(R.color.paper_card))
            card.cardElevation = density
            card.radius = 14 * density
            card.strokeColor = ctx.getColor(R.color.divider)
            card.strokeWidth = density.toInt().coerceAtLeast(1)
            holder.account.setTextColor(ctx.getColor(R.color.accent))
        }

        holder.title.text = if (note.pinned) "📌 ${note.title}" else note.title
        holder.snippet.text = note.snippet
        holder.snippet.visibility = if (note.snippet.isBlank()) View.GONE else View.VISIBLE
        holder.account.text = buildString {
            append(note.category)
            if (note.account.isNotBlank()) append(" · ").append(note.account)
        }

        if (note.pending > 0) {
            // 占位笔记：缩略图位置显示进度圈，日期位置显示处理阶段
            holder.thumbCard.visibility = View.VISIBLE
            holder.thumb.visibility = View.GONE
            holder.progress.visibility = View.VISIBLE
            holder.date.text = when (note.pending) {
                NoteStore.STAGE_QUEUED -> ctx.getString(
                    R.string.stage_queued_pos, queuePos[note.id] ?: 0,
                )
                NoteStore.STAGE_FETCH -> ctx.getString(R.string.stage_fetch)
                else -> ctx.getString(R.string.stage_ai)
            }
        } else {
            holder.progress.visibility = View.GONE
            holder.thumb.visibility = View.VISIBLE
            holder.date.text = note.savedAt.formatDate()
            ThumbLoader.load(
                holder.thumbCard, holder.thumb,
                NoteStore(holder.itemView.context), note,
            )
        }
        holder.itemView.setOnClickListener { onClick(note) }
        holder.itemView.setOnLongClickListener { onLongClick(note); true }
    }
}
