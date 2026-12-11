package com.readnote.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.readnote.app.data.ArticleFetcher
import com.readnote.app.data.NoteStore
import com.readnote.app.share.ShareProcessWorker
import kotlinx.coroutines.launch

/**
 * 分享接收跳板：全透明、不显示任何界面。
 * 收到分享 → 创建占位笔记 → 加入串行队列 → Toast 提示 → 立即关闭，
 * 用户全程停留在微信；处理进度显示在 App 列表的占位笔记上。
 */
class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val url = ArticleFetcher.extractUrl(intent?.getStringExtra(Intent.EXTRA_TEXT))
        if (url == null) {
            Toast.makeText(this, R.string.share_no_link, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        lifecycleScope.launch {
            NoteStore(this@ShareReceiverActivity).createPlaceholder(url)
            ShareProcessWorker.kick(this@ShareReceiverActivity)
            Toast.makeText(
                this@ShareReceiverActivity, R.string.share_queued_toast, Toast.LENGTH_SHORT
            ).show()
            finish()
            overridePendingTransition(0, 0)
        }
    }
}
