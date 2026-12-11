package com.readnote.app.blog

import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.readnote.app.R
import com.readnote.app.data.Note
import kotlinx.coroutines.launch

object ReadingPickDialog {
    private val AREAS = listOf(
        "neuro-symbolic" to R.string.reading_area_ns,
        "ai-infra" to R.string.reading_area_infra,
        "embodied-data" to R.string.reading_area_data,
        "embodied-rsi" to R.string.reading_area_rsi,
    )

    fun show(activity: AppCompatActivity, note: Note) {
        if (!note.url.startsWith("http://") && !note.url.startsWith("https://")) {
            toast(activity, activity.getString(R.string.reading_no_url))
            return
        }
        val api = BlogApi.from(activity)
        if (!api.canWrite) {
            toast(activity, activity.getString(R.string.blog_need_config))
            BlogConfigDialog.show(activity)
            return
        }
        val density = activity.resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padV = (8 * density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, (4 * density).toInt(), padH, 0)
        }
        container.addView(TextView(activity).apply {
            text = note.title
            textSize = 15f
            setTextColor(activity.getColor(R.color.ink))
            setPadding(0, 0, 0, padV)
        })
        container.addView(TextView(activity).apply {
            text = activity.getString(R.string.reading_area)
            textSize = 12f
            setTextColor(activity.getColor(R.color.ink_secondary))
        })
        val radioGroup = RadioGroup(activity)
        val buttonIds: List<Int> = AREAS.map { (_, resId) ->
            val btn = RadioButton(activity).apply {
                id = android.view.View.generateViewId()
                text = activity.getString(resId)
            }
            radioGroup.addView(btn)
            btn.id
        }
        container.addView(radioGroup)

        val takeawayZh = addField(activity, container, R.string.reading_takeaway_hint, multiline = true)
        val takeawayEn = addField(activity, container, R.string.reading_takeaway_en_hint, multiline = true)
        val source = addField(activity, container, R.string.reading_source_hint, initial = note.account)
        val tags = addField(activity, container, R.string.reading_tags_hint, initial = note.tags.take(4).joinToString(", "))

        container.addView(TextView(activity).apply {
            text = activity.getString(R.string.reading_help)
            textSize = 12f
            setTextColor(activity.getColor(R.color.ink_secondary))
            setPadding(0, padV, 0, 0)
            setLineSpacing(0f, 1.3f)
        })

        val scroll = ScrollView(activity).apply { addView(container) }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.reading_dialog_title)
            .setView(scroll)
            .setPositiveButton(R.string.reading_submit, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { btn ->
                val idx = buttonIds.indexOf(radioGroup.checkedRadioButtonId)
                val zh = takeawayZh.text?.toString().orEmpty().trim()
                if (idx < 0) {
                    toast(activity, activity.getString(R.string.reading_need_area))
                    return@setOnClickListener
                }
                if (zh.isEmpty()) {
                    takeawayZh.error = activity.getString(R.string.reading_need_takeaway)
                    return@setOnClickListener
                }
                val dateMatch = Regex("""^(\d{4})[-/.年](\d{1,2})""").find(note.publishTime)
                val date = dateMatch?.let { "${it.groupValues[1]}-${it.groupValues[2].padStart(2, '0')}" }.orEmpty()
                val pick = ReadingPick(
                    title = note.title,
                    url = note.url,
                    source = source.text?.toString().orEmpty(),
                    date = date,
                    area = AREAS[idx].first,
                    takeawayZh = zh,
                    takeawayEn = takeawayEn.text?.toString().orEmpty(),
                    tags = tags.text?.toString().orEmpty(),
                )
                btn.isEnabled = false
                activity.lifecycleScope.launch {
                    try {
                        api.recommendReading(pick)
                        dialog.dismiss()
                        Snackbar.make(activity.findViewById(android.R.id.content), R.string.reading_ok, Snackbar.LENGTH_LONG)
                            .setAction(R.string.reading_view) {
                                runCatching {
                                    activity.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(api.absoluteUrl("/reading/#${pick.area}")))
                                    )
                                }
                            }
                            .show()
                    } catch (e: Exception) {
                        btn.isEnabled = true
                        toast(activity, activity.getString(R.string.reading_failed, BlogApi.message(activity, e)))
                    }
                }
            }
        }
        dialog.show()
    }

    private fun addField(
        activity: AppCompatActivity,
        parent: LinearLayout,
        hintRes: Int,
        initial: String = "",
        multiline: Boolean = false,
    ): TextInputEditText {
        val input = TextInputEditText(activity).apply {
            setText(initial)
            if (multiline) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
                maxLines = 5
            } else {
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine()
            }
        }
        parent.addView(TextInputLayout(activity).apply {
            hint = activity.getString(hintRes)
            addView(input)
        })
        return input
    }

    private fun toast(activity: AppCompatActivity, msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    }
}
