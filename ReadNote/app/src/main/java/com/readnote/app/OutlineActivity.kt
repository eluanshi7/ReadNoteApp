package com.readnote.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.formatDate

/**
 * 目录页：分类为可折叠的父节点，展开后显示该分类下的全部笔记标题。
 * 长按拖动可调整目录顺序、笔记顺序及笔记所属目录；目录行的 ⋮ 可重命名。
 */
class OutlineActivity : AppCompatActivity() {

    private lateinit var store: NoteStore
    private lateinit var adapter: OutlineAdapter

    /** 折叠状态保存在内存；默认全部折叠。 */
    private val collapsed = HashSet<String>()
    private var initialized = false

    override fun onCreate(savedInstanceState: Bundle?) {
        com.readnote.app.ui.Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_outline)

        store = NoteStore(this)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.subtitle = getString(R.string.outline_drag_hint)

        adapter = OutlineAdapter(
            onCategoryClick = { category ->
                if (!collapsed.remove(category)) collapsed.add(category)
                rebuild()
            },
            onNoteClick = { note ->
                startActivity(
                    Intent(this, NoteDetailActivity::class.java)
                        .putExtra(NoteDetailActivity.EXTRA_NOTE_ID, note.id)
                )
            },
            onCategoryRename = { showRenameDialog(it) },
        )
        val list = findViewById<RecyclerView>(R.id.outlineList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        if (einkMode) list.itemAnimator = null

        ItemTouchHelper(DragCallback()).attachToRecyclerView(list)
    }

    override fun onResume() {
        super.onResume()
        rebuild()
    }

    private fun rebuild() {
        val categories = store.categories()
        if (!initialized) {
            collapsed.addAll(categories)
            initialized = true
        }
        val notes = store.all()
        val rows = mutableListOf<Row>()
        categories.forEach { cat ->
            val inCat = notes.filter { it.category == cat }.sortedBy { it.orderKey }
            if (inCat.isEmpty()) return@forEach
            val isCollapsed = cat in collapsed
            rows += Row.CategoryRow(cat, inCat.size, isCollapsed)
            if (!isCollapsed) {
                inCat.forEach { rows += Row.NoteRow(it) }
            }
        }
        adapter.submit(rows)
    }

    private fun showRenameDialog(name: String) {
        val view = layoutInflater.inflate(R.layout.dialog_input, null)
        val input = view.findViewById<EditText>(R.id.input)
        input.setText(name)
        AlertDialog.Builder(this)
            .setTitle(R.string.category_rename)
            .setView(view)
            .setPositiveButton(R.string.ok) { _, _ ->
                val newName = input.text.toString().trim()
                if (store.renameCategory(name, newName)) {
                    if (collapsed.remove(name)) collapsed.add(newName)
                    rebuild()
                } else {
                    Toast.makeText(this, R.string.category_exists, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 拖拽结束后把内存中的行顺序持久化到 NoteStore。 */
    private fun persistAfterDrag(dragged: RecyclerView.ViewHolder) {
        val rows = adapter.currentRows()

        // 1) 目录顺序 = 行列表中目录行的出现顺序
        store.reorderCategories(rows.filterIsInstance<Row.CategoryRow>().map { it.name })

        // 2) 如果被拖的是笔记行，重新计算它的归属目录与排序键
        val pos = dragged.bindingAdapterPosition
        val noteRow = rows.getOrNull(pos) as? Row.NoteRow
        if (noteRow == null) {
            rebuild()
            return
        }
        val note = noteRow.note

        var above: Note? = null
        var targetCat: String? = null
        for (i in pos - 1 downTo 0) {
            when (val r = rows[i]) {
                is Row.NoteRow -> if (above == null) above = r.note
                is Row.CategoryRow -> {
                    targetCat = r.name
                    break
                }
            }
        }
        var below: Note? = null
        for (i in pos + 1 until rows.size) {
            when (val r = rows[i]) {
                is Row.NoteRow -> {
                    below = r.note
                    break
                }
                is Row.CategoryRow -> break
            }
        }
        val cat = targetCat ?: note.category
        val keyA = above?.orderKey
        val keyB = below?.orderKey
        val newKey: Long? = when {
            keyA != null && keyB != null -> {
                val mid = keyA + (keyB - keyA) / 2
                if (mid != keyA && mid != keyB) mid else null
            }
            keyA != null -> keyA + 1000L
            keyB != null -> keyB - 1000L
            else -> -System.currentTimeMillis() // 落进折叠/空目录：排到最前
        }

        if (newKey != null) {
            store.updateNoteOrder(note.id, cat, newKey)
        } else {
            // 相邻键无中点可取：整段重编号
            var start = pos
            while (start - 1 >= 0 && rows[start - 1] !is Row.CategoryRow) start--
            val ids = mutableListOf<String>()
            var j = start
            while (j < rows.size && rows[j] !is Row.CategoryRow) {
                (rows[j] as? Row.NoteRow)?.let { ids += it.note.id }
                j++
            }
            store.applySectionOrder(cat, ids)
        }
        rebuild()
    }

    private inner class DragCallback : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        override fun isLongPressDragEnabled() = true
        override fun isItemViewSwipeEnabled() = false

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            // 笔记不允许拖到第一个目录之上
            if (to == 0 && adapter.rowAt(from) is Row.NoteRow) return false
            return adapter.moveRow(from, to)
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                viewHolder?.itemView?.alpha = 0.6f
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.alpha = 1f
            persistAfterDrag(viewHolder)
        }
    }

    sealed interface Row {
        data class CategoryRow(val name: String, val count: Int, val collapsed: Boolean) : Row
        data class NoteRow(val note: Note) : Row
    }

    class OutlineAdapter(
        private val onCategoryClick: (String) -> Unit,
        private val onNoteClick: (Note) -> Unit,
        private val onCategoryRename: (String) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val rows = mutableListOf<Row>()

        fun submit(data: List<Row>) {
            rows.clear()
            rows.addAll(data)
            notifyDataSetChanged()
        }

        fun currentRows(): List<Row> = rows.toList()

        fun rowAt(position: Int): Row? = rows.getOrNull(position)

        fun moveRow(from: Int, to: Int): Boolean {
            if (from !in rows.indices || to !in rows.indices) return false
            val item = rows.removeAt(from)
            rows.add(to, item)
            notifyItemMoved(from, to)
            return true
        }

        override fun getItemViewType(position: Int): Int =
            when (rows[position]) {
                is Row.CategoryRow -> TYPE_CATEGORY
                is Row.NoteRow -> TYPE_NOTE
            }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_CATEGORY) {
                CategoryVH(inflater.inflate(R.layout.item_outline_category, parent, false))
            } else {
                NoteVH(inflater.inflate(R.layout.item_outline_note, parent, false))
            }
        }

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.CategoryRow -> {
                    val vh = holder as CategoryVH
                    vh.name.text = row.name
                    vh.count.text = vh.itemView.context
                        .getString(R.string.category_notes_count, row.count)
                    vh.arrow.setText(
                        if (row.collapsed) R.string.outline_arrow_collapsed
                        else R.string.outline_arrow_expanded
                    )
                    vh.itemView.setOnClickListener { onCategoryClick(row.name) }
                    // 导航目录与默认目录不可重命名（程序依赖固定名称）
                    val fixed = row.name == NoteStore.NAV_CATEGORY ||
                        row.name == NoteStore.DEFAULT_CATEGORY
                    vh.more.visibility = if (fixed) View.INVISIBLE else View.VISIBLE
                    vh.more.setOnClickListener(
                        if (fixed) null
                        else ({ _: View -> onCategoryRename(row.name) })
                    )
                }
                is Row.NoteRow -> {
                    val vh = holder as NoteVH
                    vh.title.text = row.note.title
                    vh.date.text = row.note.savedAt.formatDate()
                    vh.itemView.setOnClickListener { onNoteClick(row.note) }
                }
            }
        }

        class CategoryVH(view: View) : RecyclerView.ViewHolder(view) {
            val arrow: TextView = view.findViewById(R.id.arrow)
            val name: TextView = view.findViewById(R.id.categoryName)
            val count: TextView = view.findViewById(R.id.categoryCount)
            val more: ImageButton = view.findViewById(R.id.btnMore)
        }

        class NoteVH(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.noteTitle)
            val date: TextView = view.findViewById(R.id.noteDate)
        }

        companion object {
            private const val TYPE_CATEGORY = 0
            private const val TYPE_NOTE = 1
        }
    }
}
