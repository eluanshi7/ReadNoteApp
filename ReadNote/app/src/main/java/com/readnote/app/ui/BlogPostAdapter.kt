package com.readnote.app.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.readnote.app.R
import com.readnote.app.blog.BlogPost
import com.readnote.app.data.Settings.einkMode

class BlogPostAdapter(
    private val onClick: (BlogPost) -> Unit,
    private val onLongClick: (BlogPost) -> Unit,
) : RecyclerView.Adapter<BlogPostAdapter.VH>() {

    private var items: List<BlogPost> = emptyList()

    fun submit(posts: List<BlogPost>) {
        items = posts
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_blog_post, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val post = items[position]
        val context = holder.itemView.context
        holder.title.text = post.title
        holder.summary.text = post.summary
        holder.summary.visibility = if (post.summary.isBlank()) View.GONE else View.VISIBLE
        holder.date.text = context.getString(R.string.blog_reading_fmt, post.displayDate, post.readingMinutes)
        holder.tags.text = post.tags.joinToString("  ") { "#$it" }
        holder.tags.visibility = if (post.tags.isEmpty()) View.GONE else View.VISIBLE

        val eink = context.einkMode
        if (post.isDraft) {
            holder.status.setText(R.string.blog_status_draft)
            holder.status.setTextColor(context.getColor(if (eink) android.R.color.black else R.color.warm))
            holder.status.backgroundTintList = ColorStateList.valueOf(
                context.getColor(if (eink) android.R.color.white else R.color.warm_soft)
            )
        } else {
            holder.status.setText(R.string.blog_status_published)
            holder.status.setTextColor(context.getColor(if (eink) android.R.color.black else R.color.accent))
            holder.status.backgroundTintList = ColorStateList.valueOf(
                context.getColor(if (eink) android.R.color.white else R.color.accent_soft)
            )
        }
        holder.itemView.setOnClickListener { onClick(post) }
        holder.itemView.setOnLongClickListener {
            onLongClick(post)
            true
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val status: TextView = v.findViewById(R.id.postStatus)
        val date: TextView = v.findViewById(R.id.postDate)
        val title: TextView = v.findViewById(R.id.postTitle)
        val summary: TextView = v.findViewById(R.id.postSummary)
        val tags: TextView = v.findViewById(R.id.postTags)
    }
}
