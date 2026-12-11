package com.readnote.app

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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.readnote.app.data.NoteStore

class CategoryManagerActivity : AppCompatActivity() {

    private lateinit var store: NoteStore
    private lateinit var adapter: CategoryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        com.readnote.app.ui.Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_categories)

        store = NoteStore(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        adapter = CategoryAdapter(
            onRename = { showRenameDialog(it) },
            onDelete = { confirmDelete(it) },
        )
        val list = findViewById<RecyclerView>(R.id.categoryList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        findViewById<FloatingActionButton>(R.id.fabAddCategory).setOnClickListener {
            showAddDialog()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val counts = store.categoryCounts()
        adapter.submit(
            store.categories().map { it to (counts[it] ?: 0) }
        )
    }

    private fun showAddDialog() {
        showInputDialog(getString(R.string.category_add)) { name ->
            if (store.addCategory(name)) refresh()
            else Toast.makeText(this, R.string.category_exists, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showRenameDialog(name: String) {
        showInputDialog(getString(R.string.category_rename), initial = name) { newName ->
            if (store.renameCategory(name, newName)) refresh()
            else Toast.makeText(this, R.string.category_exists, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(name: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.category_delete)
            .setMessage(R.string.category_delete_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                store.deleteCategory(name)
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showInputDialog(title: String, initial: String = "", onOk: (String) -> Unit) {
        val view = layoutInflater.inflate(R.layout.dialog_input, null)
        val input = view.findViewById<EditText>(R.id.input)
        input.setText(initial)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(view)
            .setPositiveButton(R.string.ok) { _, _ -> onOk(input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    class CategoryAdapter(
        private val onRename: (String) -> Unit,
        private val onDelete: (String) -> Unit,
    ) : RecyclerView.Adapter<CategoryAdapter.VH>() {

        private val items = mutableListOf<Pair<String, Int>>()

        fun submit(data: List<Pair<String, Int>>) {
            items.clear()
            items.addAll(data)
            notifyDataSetChanged()
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.categoryName)
            val count: TextView = view.findViewById(R.id.categoryCount)
            val more: ImageButton = view.findViewById(R.id.btnMore)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val (name, count) = items[position]
            holder.name.text = name
            holder.count.text = holder.itemView.context.getString(R.string.category_notes_count, count)
            if (name == NoteStore.DEFAULT_CATEGORY) {
                holder.more.visibility = View.INVISIBLE
                holder.more.setOnClickListener(null)
            } else {
                holder.more.visibility = View.VISIBLE
                holder.more.setOnClickListener { view ->
                    val items2 = arrayOf(
                        view.context.getString(R.string.category_rename),
                        view.context.getString(R.string.category_delete),
                    )
                    AlertDialog.Builder(view.context)
                        .setTitle(name)
                        .setItems(items2) { _, which ->
                            if (which == 0) onRename(name) else onDelete(name)
                        }
                        .show()
                }
            }
        }
    }
}
