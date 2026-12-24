package com.readnote.app

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.readnote.app.ai.AiGovernor
import com.readnote.app.ai.AiQueue
import com.readnote.app.ai.AiQueueWorker
import com.readnote.app.ai.AiStatus
import com.readnote.app.ai.RefreshAllWorker
import com.readnote.app.ai.LlmClient
import com.readnote.app.data.NoteStore
import com.readnote.app.data.Settings.AiProvider
import com.readnote.app.data.Settings.aiDiagram
import com.readnote.app.data.Settings.aiEffort
import com.readnote.app.data.Settings.aiEli5
import com.readnote.app.data.Settings.aiEnabled
import com.readnote.app.data.Settings.aiProvider
import com.readnote.app.data.Settings.apiBaseUrl
import com.readnote.app.data.Settings.apiKey
import com.readnote.app.data.Settings.autoBackupOn
import com.readnote.app.data.Settings.backupFolderUri
import com.readnote.app.data.Settings.backupLastAt
import com.readnote.app.data.Settings.einkMode
import com.readnote.app.data.Settings.keyPaging
import com.readnote.app.data.Settings.model
import com.readnote.app.data.Settings.pgyerApiKey
import com.readnote.app.data.Settings.pgyerAppKey
import com.readnote.app.data.StorageManager
import com.readnote.app.weekly.AutoBackupWorker
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var inputApiKey: TextInputEditText
    private lateinit var inputBaseUrl: TextInputEditText
    private lateinit var inputModel: TextInputEditText
    private lateinit var inputPgyerKey: TextInputEditText
    private lateinit var inputPgyerAppKey: TextInputEditText
    private lateinit var testResult: TextView
    private lateinit var btnTest: MaterialButton
    private var updatingBackupUi = false

    /** 选择自动备份文件夹（SAF 目录树），授予长期读写权限后开启每周备份。 */
    private val backupFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            backupFolderUri = uri.toString()
            autoBackupOn = true
            AutoBackupWorker.schedule(this)
            refreshBackupUi()
            Toast.makeText(this, R.string.settings_backup_on, Toast.LENGTH_SHORT).show()
        }
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusTicker = object : Runnable {
        override fun run() {
            lifecycleScope.launch {
                val (detail, refreshCount) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    AiStatus.detail(this@SettingsActivity) to AiQueue.stats(this@SettingsActivity).refresh
                }
                findViewById<TextView>(R.id.aiQueueStatus).text = detail
                findViewById<MaterialButton>(R.id.btnCancelRefresh).visibility =
                    if (refreshCount > 0) View.VISIBLE else View.GONE
            }
            statusHandler.postDelayed(this, 3000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.readnote.app.ui.Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }

        inputApiKey = findViewById(R.id.inputApiKey)
        inputBaseUrl = findViewById(R.id.inputBaseUrl)
        inputModel = findViewById(R.id.inputModel)
        inputPgyerKey = findViewById(R.id.inputPgyerKey)
        inputPgyerAppKey = findViewById(R.id.inputPgyerAppKey)
        testResult = findViewById(R.id.testResult)
        btnTest = findViewById(R.id.btnTest)

        inputApiKey.setText(apiKey)
        inputBaseUrl.setText(apiBaseUrl)
        inputModel.setText(model)
        inputPgyerKey.setText(pgyerApiKey)
        inputPgyerAppKey.setText(pgyerAppKey)

        val radioProvider = findViewById<android.widget.RadioGroup>(R.id.radioProvider)
        when (aiProvider) {
            AiProvider.DOUBAO -> radioProvider.check(R.id.radioProviderDoubao)
            AiProvider.KIMI -> radioProvider.check(R.id.radioProviderKimi)
            else -> radioProvider.check(R.id.radioProviderDeepseek)
        }
        updateProviderHelp(aiProvider)
        radioProvider.setOnCheckedChangeListener { _, checkedId ->
            val provider = when (checkedId) {
                R.id.radioProviderDoubao -> AiProvider.DOUBAO
                R.id.radioProviderKimi -> AiProvider.KIMI
                else -> AiProvider.DEEPSEEK
            }
            inputBaseUrl.setText(provider.defaultBaseUrl)
            inputModel.setText(provider.defaultModel)
            updateProviderHelp(provider)
        }

        findViewById<MaterialButton>(R.id.btnSave).setOnClickListener {
            aiProvider = when (radioProvider.checkedRadioButtonId) {
                R.id.radioProviderDoubao -> AiProvider.DOUBAO
                R.id.radioProviderKimi -> AiProvider.KIMI
                else -> AiProvider.DEEPSEEK
            }
            apiKey = inputApiKey.text.toString()
            apiBaseUrl = inputBaseUrl.text.toString()
            model = inputModel.text.toString()
            pgyerApiKey = inputPgyerKey.text.toString()
            pgyerAppKey = inputPgyerAppKey.text.toString()
            if (AiGovernor.pause(this) == AiGovernor.Pause.AUTH) AiGovernor.resume(this)
            AiQueueWorker.kick(this)
            Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
            finish()
        }

        btnTest.setOnClickListener {
            val key = inputApiKey.text.toString().trim()
            if (key.isBlank()) {
                testResult.setText(R.string.settings_key_empty)
                return@setOnClickListener
            }
            btnTest.isEnabled = false
            testResult.setText(R.string.settings_testing)
            lifecycleScope.launch {
                LlmClient(
                    this@SettingsActivity,
                    key,
                    inputModel.text.toString().trim(),
                    baseUrl = inputBaseUrl.text.toString(),
                ).testConnection()
                    .onSuccess { count ->
                        testResult.text = getString(R.string.settings_test_ok, count)
                    }
                    .onFailure { e ->
                        testResult.text = getString(R.string.settings_test_fail, e.message)
                    }
                btnTest.isEnabled = true
            }
        }

        // AI 整理总开关：切换即保存
        val switchAiEnabled = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(
            R.id.switchAiEnabled
        )
        switchAiEnabled.isChecked = aiEnabled
        switchAiEnabled.setOnCheckedChangeListener { _, checked ->
            aiEnabled = checked
            if (checked) AiQueueWorker.kick(this)
        }

        // AI 生成速度档位：选中即保存
        val radioEffort = findViewById<android.widget.RadioGroup>(R.id.radioEffort)
        when (aiEffort) {
            "medium" -> radioEffort.check(R.id.radioEffortMedium)
            "high" -> radioEffort.check(R.id.radioEffortHigh)
            else -> radioEffort.check(R.id.radioEffortLow)
        }
        radioEffort.setOnCheckedChangeListener { _, checkedId ->
            aiEffort = when (checkedId) {
                R.id.radioEffortMedium -> "medium"
                R.id.radioEffortHigh -> "high"
                else -> "low"
            }
        }

        // 白话解读开关：切换即保存
        val switchEli5 = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(
            R.id.switchEli5
        )
        switchEli5.isChecked = aiEli5
        switchEli5.setOnCheckedChangeListener { _, checked -> aiEli5 = checked }

        // 一图看懂框图开关：切换即保存
        val switchDiagram = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(
            R.id.switchDiagram
        )
        switchDiagram.isChecked = aiDiagram
        switchDiagram.setOnCheckedChangeListener { _, checked -> aiDiagram = checked }

        // 批量刷新所有笔记：后台串行执行，进度实时显示
        findViewById<MaterialButton>(R.id.btnEli5Batch).setOnClickListener {
            if (apiKey.isBlank()) {
                testResult.setText(R.string.settings_key_empty)
                return@setOnClickListener
            }
            RefreshAllWorker.enqueue(this)
        }
        observeEli5Batch()
        findViewById<MaterialButton>(R.id.btnCancelRefresh).setOnClickListener {
            lifecycleScope.launch {
                val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    AiQueue.cancelPriority(this@SettingsActivity, AiQueue.P_REFRESH)
                }
                Toast.makeText(this@SettingsActivity, getString(R.string.ai_refresh_cancelled, n), Toast.LENGTH_LONG).show()
            }
        }

        findViewById<MaterialButton>(R.id.btnCleanImages).setOnClickListener {
            confirmCleanImages()
        }

        // 自动备份：选择文件夹（SAF）后开启每周定时备份，保留最近 4 份
        findViewById<MaterialButton>(R.id.btnPickBackupFolder).setOnClickListener {
            backupFolderLauncher.launch(null)
        }
        findViewById<MaterialSwitch>(R.id.switchAutoBackup).setOnCheckedChangeListener { _, on ->
            if (updatingBackupUi) return@setOnCheckedChangeListener
            if (on) {
                if (backupFolderUri.isBlank()) {
                    updatingBackupUi = true
                    findViewById<MaterialSwitch>(R.id.switchAutoBackup).isChecked = false
                    updatingBackupUi = false
                    Toast.makeText(this, R.string.settings_backup_pick_first, Toast.LENGTH_LONG).show()
                    backupFolderLauncher.launch(null)
                } else {
                    autoBackupOn = true
                    AutoBackupWorker.schedule(this)
                    Toast.makeText(this, R.string.settings_backup_on, Toast.LENGTH_SHORT).show()
                }
            } else {
                autoBackupOn = false
                AutoBackupWorker.cancel(this)
            }
            refreshBackupUi()
        }
        refreshBackupUi()

        // 墨水屏模式开关：切换后立即重建界面生效
        val switchEink = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(
            R.id.switchEink
        )
        switchEink.isChecked = einkMode
        switchEink.setOnCheckedChangeListener { _, checked ->
            if (checked != einkMode) {
                einkMode = checked
                recreate()
            }
        }

        // 实体按键翻页：保存即可，无需重建
        val switchKeyPaging = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(
            R.id.switchKeyPaging
        )
        switchKeyPaging.isChecked = keyPaging
        switchKeyPaging.setOnCheckedChangeListener { _, checked ->
            keyPaging = checked
        }
    }

    override fun onResume() {
        super.onResume()
        loadStorageStats()
        loadVersionInfo()
        statusHandler.post(statusTicker)
    }

    override fun onPause() {
        super.onPause()
        statusHandler.removeCallbacks(statusTicker)
    }

    private fun updateProviderHelp(provider: AiProvider) {
        findViewById<TextView>(R.id.settingsHelp).setText(provider.helpRes)
    }

    private fun refreshBackupUi() {
        val switch = findViewById<MaterialSwitch>(R.id.switchAutoBackup)
        val status = findViewById<TextView>(R.id.autoBackupStatus)
        updatingBackupUi = true
        switch.isChecked = autoBackupOn && backupFolderUri.isNotBlank()
        updatingBackupUi = false
        if (backupFolderUri.isBlank()) {
            status.setText(R.string.settings_backup_help)
            return
        }
        val name = runCatching {
            DocumentFile.fromTreeUri(this, backupFolderUri.toUri())?.name
        }.getOrNull() ?: backupFolderUri
        status.text = if (backupLastAt > 0) {
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(backupLastAt))
            getString(R.string.settings_backup_status_fmt, name, time)
        } else {
            getString(R.string.settings_backup_status_never, name)
        }
    }

    /** 应用信息：当前版本号 + 安装/更新时间。 */
    private fun loadVersionInfo() {
        runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            val time = java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm", java.util.Locale.getDefault(),
            ).format(java.util.Date(info.lastUpdateTime))
            findViewById<TextView>(R.id.versionInfo).text = getString(
                R.string.settings_version_fmt,
                info.versionName ?: "?",
                info.longVersionCode,
                time,
            )
        }
    }

    // ---------- 批量补白话解读 ----------

    private fun observeEli5Batch() {
        val status = findViewById<TextView>(R.id.eli5Status)
        androidx.work.WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(com.readnote.app.ai.RefreshAllWorker.UNIQUE_NAME)
            .observe(this) { infos ->
                val info = infos?.firstOrNull() ?: return@observe
                when (info.state) {
                    androidx.work.WorkInfo.State.RUNNING -> {
                        status.setText(R.string.settings_eli5_running)
                    }
                    androidx.work.WorkInfo.State.SUCCEEDED -> {
                        val done = info.outputData.getInt(com.readnote.app.ai.RefreshAllWorker.KEY_DONE, 0)
                        val failed = info.outputData.getInt(com.readnote.app.ai.RefreshAllWorker.KEY_FAILED, 0)
                        val total = info.outputData.getInt(com.readnote.app.ai.RefreshAllWorker.KEY_TOTAL, 0)
                        status.text = if (total == 0 || (done == 0 && failed == 0)) getString(R.string.settings_eli5_none)
                        else getString(R.string.settings_eli5_done, done, failed)
                    }
                    androidx.work.WorkInfo.State.FAILED -> {
                        status.text = info.outputData.getString(com.readnote.app.ai.RefreshAllWorker.KEY_ERROR)
                            ?: getString(R.string.settings_test_fail, "")
                    }
                    else -> Unit
                }
            }
    }

    // ---------- 存储占用 ----------

    private fun loadStorageStats() {
        val view = findViewById<TextView>(R.id.storageStats)
        view.setText(R.string.storage_stats_loading)
        lifecycleScope.launch {
            val s = StorageManager(NoteStore(this@SettingsActivity)).computeStats()
            view.text = getString(
                R.string.storage_stats_fmt,
                s.noteCount,
                StorageManager.formatSize(s.totalBytes),
                StorageManager.formatSize(s.imageBytes),
                s.imageCount,
            )
        }
    }

    private fun confirmCleanImages() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.settings_clean_images)
            .setMessage(R.string.settings_clean_confirm)
            .setPositiveButton(R.string.ok) { _, _ -> runCleanImages() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun runCleanImages() {
        val btn = findViewById<MaterialButton>(R.id.btnCleanImages)
        btn.isEnabled = false
        btn.setText(R.string.settings_clean_working)
        lifecycleScope.launch {
            val r = StorageManager(NoteStore(this@SettingsActivity)).cleanupImages()
            Toast.makeText(
                this@SettingsActivity,
                getString(
                    R.string.settings_clean_result,
                    StorageManager.formatSize(r.freedBytes), r.removedFiles,
                ),
                Toast.LENGTH_LONG,
            ).show()
            btn.isEnabled = true
            btn.setText(R.string.settings_clean_images)
            loadStorageStats()
        }
    }
}
