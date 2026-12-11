package com.readnote.app.blog

import android.text.InputType
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.readnote.app.R
import com.readnote.app.data.Settings.blogToken
import com.readnote.app.data.Settings.normalizeSiteUrl
import com.readnote.app.data.Settings.siteUrl
import kotlinx.coroutines.launch

object BlogConfigDialog {

    fun show(activity: AppCompatActivity, onSaved: () -> Unit = {}) {
        val density = activity.resources.displayMetrics.density
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (24 * density).toInt()
            val padV = (8 * density).toInt()
            setPadding(padH, padV, padH, 0)
        }
        val urlInput = TextInputEditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(activity.siteUrl)
        }
        val tokenInput = TextInputEditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
            setText(activity.blogToken)
        }
        container.addView(TextInputLayout(activity).apply {
            hint = activity.getString(R.string.blog_cfg_url_hint)
            addView(urlInput)
        })
        container.addView(TextInputLayout(activity).apply {
            hint = activity.getString(R.string.blog_cfg_token_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(tokenInput)
        })
        container.addView(TextView(activity).apply {
            text = activity.getString(R.string.blog_cfg_help)
            textSize = 12f
            setTextColor(activity.getColor(R.color.ink_secondary))
            setPadding(0, (8 * density).toInt(), 0, 0)
            setLineSpacing(0f, 1.3f)
        })

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.blog_server_settings)
            .setView(container)
            .setPositiveButton(R.string.blog_cfg_test, null)
            .setNeutralButton(R.string.blog_cfg_clear) { _, _ ->
                activity.siteUrl = ""
                activity.blogToken = ""
            }
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { btn ->
                val url = normalizeSiteUrl(urlInput.text?.toString().orEmpty())
                val token = tokenInput.text?.toString().orEmpty().trim()
                activity.siteUrl = url
                activity.blogToken = token
                if (url.isBlank()) {
                    dialog.dismiss()
                    return@setOnClickListener
                }
                btn.isEnabled = false
                toast(activity, activity.getString(R.string.blog_cfg_testing))
                activity.lifecycleScope.launch {
                    try {
                        val api = BlogApi(url, token)
                        if (token.isBlank()) {
                            api.health()
                            toast(activity, activity.getString(R.string.blog_cfg_ok_readonly))
                        } else {
                            api.checkAuth()
                            toast(activity, activity.getString(R.string.blog_cfg_ok))
                        }
                        dialog.dismiss()
                    } catch (e: Exception) {
                        btn.isEnabled = true
                        toast(activity, activity.getString(R.string.blog_cfg_fail, BlogApi.message(activity, e)))
                    }
                }
            }
        }
        dialog.setOnDismissListener { onSaved() }
        dialog.show()
    }

    private fun toast(activity: AppCompatActivity, msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    }
}
