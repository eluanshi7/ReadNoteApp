package com.readnote.app.ui

import android.app.Activity
import com.readnote.app.R
import com.readnote.app.data.Settings.einkMode

/** 墨水屏模式辅助：在 setContentView 之前应用纯黑白零动画主题。 */
object Eink {
    fun apply(activity: Activity) {
        if (activity.einkMode) {
            activity.setTheme(R.style.Theme_ReadNote_EInk)
        }
    }
}
