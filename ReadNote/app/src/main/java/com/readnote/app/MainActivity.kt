package com.readnote.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.chip.Chip
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.readnote.app.ai.AiGovernor
import com.readnote.app.ai.AiQueue
import com.readnote.app.ai.AiQueueWorker
import com.readnote.app.ai.AiStatus
import com.readnote.app.ai.RetryRawNotesWorker
import com.readnote.app.data.ArticleFetcher
import com.readnote.app.data.BackupUtils
import com.readnote.app.data.ImportUtils
import com.readnote.app.data.Note
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Recommender
import com.readnote.app.data.Settings.autoBackupOn
import com.readnote.app.data.Settings.backupFolderUri
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.Settings.pgyerApiKey
import com.readnote.app.data.Settings.pgyerAppKey
import com.readnote.app.data.Settings.keyPaging
import com.readnote.app.data.Settings.syncAutoLaunch
import com.readnote.app.data.Settings.syncCode
import com.readnote.app.data.Settings.syncHost
import com.readnote.app.data.Settings.syncServerOn
import com.readnote.app.data.ThumbBackfill
import com.readnote.app.ui.BlogPanel
import com.readnote.app.ui.Eink
import com.readnote.app.ui.NoteAdapter
import com.readnote.app.ui.SitePanel
import com.readnote.app.ui.ThumbLoader
import com.readnote.app.update.UpdateChecker
import com.readnote.app.update.UpdateException
import com.readnote.app.update.UpdateInfo
import com.readnote.app.weekly.AutoBackupWorker
import com.readnote.app.graph.GraphActivity
import com.readnote.app.share.ShareProcessWorker
import com.readnote.app.weekly.WeeklyReportWorker
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    enum class Tab { NOTES, SITE, BLOG }

    companion object {
        const val STATE_TAB = "home_tab"
    }

    private var currentTab = Tab.NOTES
    private lateinit var bottomNav: BottomNavigationView
    private var sitePanel: SitePanel? = null
    private var blogPanel: BlogPanel? = null
    private var lastAiPending = -1

    private lateinit var store: NoteStore
    private lateinit var adapter: NoteAdapter
    private lateinit var chipContainer: LinearLayout
    private lateinit var emptyView: View
    private lateinit var emptyText: TextView

    private var currentCategory: String? = null
    private var currentQuery: String = ""
    private var exactMode: Boolean = false
    private var searchJob: Job? = null
    private var autoUpdateChecked = false
    private var appliedEink = false

    /** 有占位笔记在处理时，每 2 秒刷新一次列表显示进度。 */
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // 队列停滞检测：进度签名（哪些占位、处于何阶段）长时间不变 → 判定卡死
    private var lastQueueSignature = ""
    private var lastQueueProgressAt = 0L

    private val pendingPoller = object : Runnable {
        override fun run() {
            val self = this
            lifecycleScope.launch {
                val pending = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    store.all().filter { it.pending > 0 }
                }
                if (pending.isNotEmpty()) {
                    // 自愈：有待处理占位就确保队列处理器在运行
                    ShareProcessWorker.kick(this@MainActivity)

                    // 停滞检测：12 分钟无任何进展 → 强制重启队列
                    val now = System.currentTimeMillis()
                    val sig = pending.joinToString("|") { "${it.id}:${it.pending}:${it.updatedAt}" }
                    if (sig != lastQueueSignature) {
                        lastQueueSignature = sig
                        lastQueueProgressAt = now
                    } else if (now - lastQueueProgressAt > 12 * 60_000L) {
                        lastQueueProgressAt = now
                        ShareProcessWorker.restart(this@MainActivity)
                        toast(getString(R.string.queue_restarted))
                    }
                    refresh()
                    uiHandler.postDelayed(self, 2000)
                } else {
                    lastQueueSignature = ""
                }
            }
        }
    }

    private val backupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            BackupUtils.exportZip(this@MainActivity, uri)
                .onSuccess { toast(getString(R.string.backup_success)) }
                .onFailure { toast(getString(R.string.backup_failed)) }
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val report = ImportUtils.importZip(this@MainActivity, uri, store)
            if (report.imported == 0 && report.failed > 0) {
                toast(getString(R.string.import_failed))
            } else {
                toast(getString(R.string.import_success, report.imported, report.skipped, report.failed))
            }
            refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        appliedEink = einkMode
        Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = NoteStore(this)

        // 设备同步：开关打开时，App 启动即拉起局域网同步服务
        if (syncServerOn) {
            com.readnote.app.sync.SyncServer.start(applicationContext)
        }
        // 接收端：WiFi 下启动自动同步一次
        maybeAutoSync()

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.inflateMenu(R.menu.menu_main)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_categories -> {
                    startActivity(Intent(this, CategoryManagerActivity::class.java)); true
                }
                R.id.action_backfill -> { confirmBackfill(); true }
                R.id.action_backup -> { startBackup(); true }
                R.id.action_outline -> {
                    startActivity(Intent(this, OutlineActivity::class.java)); true
                }
                R.id.action_import -> {
                    importLauncher.launch(arrayOf("application/zip", "application/octet-stream")); true
                }
                R.id.action_feed -> {
                    feedMode = true
                    applyHomeMode()
                    true
                }
                R.id.action_sync -> {
                    startActivity(Intent(this, SyncActivity::class.java)); true
                }
                R.id.action_restart_queue -> {
                    ShareProcessWorker.restart(this)
                    AiGovernor.resume(this)
                    AiQueueWorker.kick(this)
                    toast(getString(R.string.queue_restart_done))
                    refresh()
                    true
                }
                R.id.action_update -> { checkUpdate(manual = true); true }
                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java)); true
                }
                else -> false
            }
        }
        val searchView = toolbar.menu.findItem(R.id.action_search).actionView as SearchView
        searchView.queryHint = getString(R.string.search_hint)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?) = true
            override fun onQueryTextChange(newText: String?): Boolean {
                searchJob?.cancel()
                searchJob = lifecycleScope.launch {
                    delay(250)
                    currentQuery = newText.orEmpty()
                    refresh()
                }
                return true
            }
        })

        chipContainer = findViewById(R.id.categoryChips)
        emptyView = findViewById(R.id.emptyView)
        emptyText = findViewById(R.id.emptyText)

        adapter = NoteAdapter(
            onClick = { openNote(it) },
            onLongClick = { showNoteActions(it) },
        )
        val list = findViewById<RecyclerView>(R.id.noteList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        // 墨水屏模式关闭列表动画，避免刷新残影
        if (einkMode) list.itemAnimator = null

        findViewById<FloatingActionButton>(R.id.fabAdd).setOnClickListener { showAddLinkDialog() }

        // 推荐流：全屏竖滑卡片（无标题栏）；按住下滑回列表，列表页菜单「推荐」返回
        feedPager = findViewById(R.id.feedPager)
        feedPager.orientation = androidx.viewpager2.widget.ViewPager2.ORIENTATION_VERTICAL
        feedAdapter = com.readnote.app.ui.FeedAdapter(store) { openNote(it) }
        feedPager.adapter = feedAdapter
        feedMode = true
        applyHomeMode()
        setupTabs(savedInstanceState)

        WeeklyReportWorker.schedule(this)
        RetryRawNotesWorker.schedule(this)
        if (autoBackupOn && backupFolderUri.isNotBlank()) AutoBackupWorker.schedule(this)
        maybeAutoCheckUpdate()
        maybePromptBackfill()
    }

    // ---------- 底部导航：笔记 / 站点 / 博客 ----------

    private val tabBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (currentTab == Tab.SITE && sitePanel?.handleBack() == true) return
            bottomNav.selectedItemId = R.id.nav_notes
        }
    }

    private fun setupTabs(savedInstanceState: Bundle?) {
        bottomNav = findViewById(R.id.bottomNav)
        onBackPressedDispatcher.addCallback(this, tabBackCallback)
        bottomNav.setOnItemSelectedListener { item ->
            val tab = when (item.itemId) {
                R.id.nav_blog -> Tab.BLOG
                R.id.nav_site -> Tab.SITE
                else -> Tab.NOTES
            }
            showTab(tab)
            true
        }
        bottomNav.setOnItemReselectedListener { item ->
            when (item.itemId) {
                R.id.nav_blog -> blogPanel?.refresh()
                R.id.nav_notes -> if (!feedMode) findViewById<RecyclerView>(R.id.noteList).scrollToPosition(0)
            }
        }
        val restored = savedInstanceState?.getString(STATE_TAB)
            ?.let { runCatching { Tab.valueOf(it) }.getOrNull() }
        if (restored != null && restored != Tab.NOTES) {
            bottomNav.selectedItemId = if (restored == Tab.SITE) R.id.nav_site else R.id.nav_blog
        }
    }

    private fun showTab(tab: Tab) {
        val previous = currentTab
        currentTab = tab
        findViewById<View>(R.id.notesPane).visibility = if (tab == Tab.NOTES) View.VISIBLE else View.GONE
        findViewById<View>(R.id.sitePane).visibility = if (tab == Tab.SITE) View.VISIBLE else View.GONE
        findViewById<View>(R.id.blogPane).visibility = if (tab == Tab.BLOG) View.VISIBLE else View.GONE
        tabBackCallback.isEnabled = tab != Tab.NOTES
        if (previous == Tab.SITE && tab != Tab.SITE) sitePanel?.onHidden()
        when (tab) {
            Tab.NOTES -> if (previous != Tab.NOTES) {
                if (feedMode) loadFeed() else refresh()
            }
            Tab.SITE -> {
                val panel = sitePanel ?: SitePanel(this, findViewById(R.id.sitePane)).also { sitePanel = it }
                panel.onShown()
            }
            Tab.BLOG -> {
                val panel = blogPanel ?: BlogPanel(this, findViewById(R.id.blogPane)).also { blogPanel = it }
                panel.onShown()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, currentTab.name)
    }

    override fun onDestroy() {
        sitePanel?.onDestroy()
        sitePanel = null
        super.onDestroy()
    }

    // ---------- 推荐流「按住下滑回列表」手势 ----------

    private var feedDownAt = 0L
    private var feedDownY = 0f
    private var feedLongPressed = false

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (currentTab == Tab.NOTES && feedMode && ::feedPager.isInitialized && feedPager.visibility == View.VISIBLE) {
            val density = resources.displayMetrics.density
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    feedDownAt = ev.eventTime
                    feedDownY = ev.rawY
                    feedLongPressed = false
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!feedLongPressed && ev.eventTime - feedDownAt > 450) {
                        feedLongPressed = true
                    }
                    if (feedLongPressed && ev.rawY - feedDownY > 120 * density) {
                        feedLongPressed = false
                        feedMode = false
                        applyHomeMode()
                    }
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL,
                -> feedLongPressed = false
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** 首页模式：true=推荐流全屏（本次会话），false=列表。每次启动默认推荐流。 */
    private var feedMode = true

    private lateinit var feedPager: androidx.viewpager2.widget.ViewPager2
    private lateinit var feedAdapter: com.readnote.app.ui.FeedAdapter

    /** 推荐流：全屏卡片（隐藏标题栏与分类栏）；列表：恢复原始界面。 */
    private fun applyHomeMode() {
        val feed = feedMode
        feedPager.visibility = if (feed) View.VISIBLE else View.GONE
        findViewById<View>(R.id.noteList).visibility = if (feed) View.GONE else View.VISIBLE
        findViewById<View>(R.id.chipsScroll).visibility = if (feed) View.GONE else View.VISIBLE
        findViewById<View>(R.id.toolbar).visibility = if (feed) View.GONE else View.VISIBLE
        if (feed) loadFeed() else refresh()
    }

    /** 加载今日推荐（以当天日期为种子，一天内稳定、每天换新）。 */
    private fun loadFeed() {
        lifecycleScope.launch {
            val notes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                Recommender.daily(store)
            }
            feedAdapter.submit(notes)
            emptyView.visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
            if (notes.isEmpty()) emptyText.setText(R.string.feed_empty)
        }
    }

    /** 推荐流模式下，音量键/翻页键上下翻卡片（墨水屏友好）。 */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (currentTab == Tab.NOTES && feedMode && (einkMode || keyPaging) && feedPager.visibility == View.VISIBLE) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
                android.view.KeyEvent.KEYCODE_PAGE_DOWN,
                android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                -> {
                    feedPager.setCurrentItem(feedPager.currentItem + 1, false)
                    return true
                }
                android.view.KeyEvent.KEYCODE_VOLUME_UP,
                android.view.KeyEvent.KEYCODE_PAGE_UP,
                android.view.KeyEvent.KEYCODE_DPAD_UP,
                -> {
                    feedPager.setCurrentItem((feedPager.currentItem - 1).coerceAtLeast(0), false)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (currentTab == Tab.NOTES && feedMode && (einkMode || keyPaging) && feedPager.visibility == View.VISIBLE) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
                android.view.KeyEvent.KEYCODE_VOLUME_UP,
                android.view.KeyEvent.KEYCODE_PAGE_DOWN,
                android.view.KeyEvent.KEYCODE_PAGE_UP,
                android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                android.view.KeyEvent.KEYCODE_DPAD_UP,
                -> return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        if (appliedEink != einkMode) {
            appliedEink = einkMode
            recreate()
            return
        }
        when (currentTab) {
            Tab.NOTES -> if (feedMode) loadFeed() else refresh()
            Tab.SITE -> sitePanel?.onShown()
            Tab.BLOG -> blogPanel?.refresh()
        }
        uiHandler.post(pendingPoller)
        uiHandler.post(aiStatusPoller)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (AiQueue.stats(this@MainActivity).waiting > 0) AiQueueWorker.kick(this@MainActivity)
        }
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(pendingPoller)
        uiHandler.removeCallbacks(aiStatusPoller)
        if (currentTab == Tab.SITE) sitePanel?.onHidden()
    }

    private val aiStatusPoller = object : Runnable {
        override fun run() {
            val self = this
            lifecycleScope.launch {
                val (line, pending) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val stats = AiQueue.stats(this@MainActivity)
                    AiStatus.line(this@MainActivity) to (stats.waiting + stats.running)
                }
                findViewById<MaterialToolbar>(R.id.toolbar).subtitle = line
                if (lastAiPending >= 0 && pending < lastAiPending && currentTab == Tab.NOTES && !feedMode) {
                    refresh()
                }
                lastAiPending = pending
                uiHandler.postDelayed(self, 3000L)
            }
        }
    }

    private fun refresh() {
        lifecycleScope.launch {
            val notes = store.search(currentQuery, currentCategory, exactMode)
            // 队列位次：按入队时间排序，第 1 位正在/即将被处理
            val pendingOrdered = notes.filter { it.pending > 0 }.sortedBy { it.savedAt }
            adapter.setQueuePositions(
                pendingOrdered.mapIndexed { i, n -> n.id to (i + 1) }.toMap()
            )
            adapter.submitList(notes)
            renderChips()
            val searching = currentQuery.isNotBlank()
            emptyView.visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
            emptyText.setText(if (searching) R.string.empty_search else R.string.empty_notes)
        }
    }

    private fun renderChips() {
        val categories = store.categories()
        chipContainer.removeAllViews()
        val entries = listOf<String?>(null) + categories
        entries.forEach { cat ->
            val chip = Chip(this).apply {
                text = cat ?: getString(R.string.category_all)
                isCheckable = true
                isChecked = currentCategory == cat
                setOnClickListener {
                    currentCategory = cat
                    refresh()
                }
            }
            chipContainer.addView(chip, chipParams())
        }
        // 检索模式切换：默认模糊（空格分词全部命中），可切精确短语
        val modeChip = Chip(this).apply {
            text = getString(R.string.search_exact)
            isCheckable = true
            isChecked = exactMode
            setOnClickListener {
                exactMode = !exactMode
                refresh()
            }
        }
        chipContainer.addView(modeChip, chipParams())
    }

    private fun chipParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { marginEnd = dp(8) }

    // ---------- 自动更新 ----------

    private fun maybeAutoCheckUpdate() {
        if (autoUpdateChecked) return
        autoUpdateChecked = true
        if (pgyerApiKey.isNotBlank() && pgyerAppKey.isNotBlank()) {
            checkUpdate(manual = false)
        }
    }

    private fun checkUpdate(manual: Boolean) {
        val key = pgyerApiKey
        val appKey = pgyerAppKey
        if (key.isBlank() || appKey.isBlank()) {
            if (manual) toast(getString(R.string.update_not_configured))
            return
        }
        if (manual) toast(getString(R.string.update_checking))
        lifecycleScope.launch {
            try {
                val info = UpdateChecker().check(
                    key, appKey, UpdateChecker.currentVersionCode(this@MainActivity)
                )
                if (info == null) {
                    if (manual) toast(getString(R.string.update_latest))
                } else {
                    showUpdateDialog(info)
                }
            } catch (e: UpdateException) {
                if (manual) toast(e.message ?: getString(R.string.update_download_failed))
            } catch (e: Exception) {
                if (manual) toast(getString(R.string.update_download_failed))
            }
        }
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_found_title, info.versionName))
            .setMessage(info.description.ifBlank { null })
            .setPositiveButton(R.string.update_download) { _, _ -> downloadAndInstall(info) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun downloadAndInstall(info: UpdateInfo) {
        val progressView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), 0)
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
        }
        val label = TextView(this)
        progressView.addView(bar)
        progressView.addView(label)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_found_title, info.versionName))
            .setView(progressView)
            .setCancelable(false)
            .create()
        dialog.show()

        val target = File(cacheDir, "apk/readnote-${info.versionName}.apk")
        lifecycleScope.launch {
            val ok = UpdateChecker().downloadApk(info.downloadUrl, target) { pct ->
                bar.progress = pct
                label.text = getString(R.string.update_downloading, pct)
            }
            dialog.dismiss()
            if (ok) {
                UpdateChecker.install(this@MainActivity, target)
            } else {
                toast(getString(R.string.update_download_failed))
            }
        }
    }

    // ---------- 笔记操作 ----------

    // ---------- 启动自动同步（接收端） ----------

    private var autoSyncTried = false

    /** 连 WiFi 且已配置过手机地址时，启动后后台自动同步一次。 */
    private fun maybeAutoSync() {
        if (autoSyncTried) return
        autoSyncTried = true
        if (!syncAutoLaunch) return
        val host = syncHost
        val code = syncCode
        if (host.isBlank() || code.isBlank()) return
        if (!onWifi()) return
        lifecycleScope.launch {
            val result = com.readnote.app.sync.SyncClient(applicationContext)
                .sync(host, code) { /* 静默，不打断启动 */ }
            result
                .onSuccess { s ->
                    if (s.added + s.updated + s.deleted > 0) {
                        toast(getString(R.string.sync_auto_toast, s.added, s.updated, s.deleted))
                        refresh()
                    }
                }
                .onFailure {
                    toast(getString(R.string.sync_failed_fmt, it.message ?: ""))
                }
        }
    }

    private fun onWifi(): Boolean {
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun openNote(note: Note) {
        // 墨水屏模式默认用原生文本阅读器（导航目录等链接页除外，需网页渲染）
        if (einkMode && note.pending == 0 && note.category != NoteStore.NAV_CATEGORY) {
            startActivity(
                Intent(this, TextReaderActivity::class.java)
                    .putExtra(TextReaderActivity.EXTRA_NOTE_ID, note.id)
            )
            return
        }
        startActivity(
            Intent(this, NoteDetailActivity::class.java)
                .putExtra(NoteDetailActivity.EXTRA_NOTE_ID, note.id)
        )
    }

    private fun showNoteActions(note: Note) {
        val items = arrayOf(
            getString(R.string.detail_move_category),
            getString(R.string.detail_delete),
        )
        AlertDialog.Builder(this)
            .setTitle(note.title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showMoveCategoryDialog(note)
                    1 -> confirmDelete(note)
                }
            }
            .show()
    }

    private fun showMoveCategoryDialog(note: Note) {
        val categories = store.categories().toTypedArray()
        val checked = categories.indexOf(note.category).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.detail_move_category)
            .setSingleChoiceItems(categories, checked) { dialog, which ->
                store.moveNote(note.id, categories[which])
                dialog.dismiss()
                refresh()
            }
            .show()
    }

    private fun confirmDelete(note: Note) {
        AlertDialog.Builder(this)
            .setTitle(R.string.detail_delete)
            .setMessage(R.string.detail_delete_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                store.deleteNote(note.id)
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAddLinkDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_input, null)
        val input = view.findViewById<EditText>(R.id.input)
        input.hint = getString(R.string.add_link_hint)
        AlertDialog.Builder(this)
            .setTitle(R.string.menu_add_link)
            .setView(view)
            .setPositiveButton(R.string.ok) { _, _ ->
                val url = ArticleFetcher.extractUrl(input.text.toString())
                if (url == null) {
                    toast(getString(R.string.share_no_link))
                } else {
                    startActivity(
                        Intent(this, ShareReceiverActivity::class.java)
                            .putExtra(Intent.EXTRA_TEXT, url)
                    )
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------- 批量补全缩略图 ----------

    private var backfillJob: Job? = null

    private fun confirmBackfill(autoPrompt: Boolean = false) {
        if (backfillJob?.isActive == true) return
        lifecycleScope.launch {
            val missing = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ThumbBackfill(store).countMissing()
            }
            if (missing == 0) {
                if (!autoPrompt) toast(getString(R.string.backfill_none_missing))
                return@launch
            }
            val msg = if (autoPrompt) getString(R.string.backfill_auto_prompt, missing)
            else getString(R.string.backfill_confirm_msg, missing)
            AlertDialog.Builder(this@MainActivity)
                .setTitle(R.string.backfill_confirm_title)
                .setMessage(msg)
                .setPositiveButton(R.string.ok) { _, _ -> runBackfill() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun runBackfill() {
        val progressView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), 0)
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        val label = TextView(this)
        progressView.addView(bar)
        progressView.addView(label)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.backfill_confirm_title)
            .setView(progressView)
            .setNegativeButton(R.string.cancel) { _, _ -> backfillJob?.cancel() }
            .create()
        dialog.show()

        backfillJob = lifecycleScope.launch {
            val result = try {
                ThumbBackfill(store).run { done, total, title ->
                    // 进度回调发生在 IO 线程，UI 更新必须切回主线程
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        bar.max = total
                        bar.progress = done
                        label.text = getString(R.string.backfill_progress, done, total, title)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                null // 用户取消：静默收尾
            }
            dialog.dismiss()
            if (result != null) {
                ThumbLoader.reset()
                toast(
                    getString(
                        R.string.backfill_result,
                        result.ok, result.noLink, result.failed, result.skipped,
                    )
                )
                refresh()
            }
        }
    }

    /** 首次启动时提示一次补全缩略图。 */
    private fun maybePromptBackfill() {
        val prefs = getSharedPreferences("backfill", MODE_PRIVATE)
        if (prefs.getBoolean("prompted", false)) return
        prefs.edit().putBoolean("prompted", true).apply()
        confirmBackfill(autoPrompt = true)
    }

    private fun startBackup() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date())
        backupLauncher.launch(getString(R.string.backup_file_name, stamp))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
