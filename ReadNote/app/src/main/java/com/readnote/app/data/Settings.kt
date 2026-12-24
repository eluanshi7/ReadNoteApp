package com.readnote.app.data

import android.content.Context
import androidx.annotation.StringRes
import com.readnote.app.R

object Settings {
    private const val PREFS = "settings"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_MODEL = "model"
    private const val KEY_AI_PROVIDER = "ai_provider"
    private const val KEY_API_BASE_URL = "api_base_url"
    private const val KEY_PGYER_API_KEY = "pgyer_api_key"
    private const val KEY_PGYER_APP_KEY = "pgyer_app_key"
    private const val KEY_EINK_MODE = "eink_mode"
    private const val KEY_TEXT_ZOOM = "text_zoom"
    private const val KEY_KEY_PAGING = "key_paging"

    const val DEFAULT_MODEL = "kimi-k3"
    const val DEFAULT_SITE_URL = "https://guozhou-9yi.pages.dev"
    private const val LEGACY_MODEL = "kimi-k2-0905-preview"

    enum class AiProvider(
        val id: String,
        val defaultBaseUrl: String,
        val defaultModel: String,
        @StringRes val helpRes: Int,
    ) {
        DEEPSEEK(
            "deepseek",
            "https://api.deepseek.com",
            "deepseek-flash",
            R.string.settings_help_deepseek,
        ),
        DOUBAO(
            "doubao",
            "https://ark.cn-beijing.volces.com/api/v3",
            "doubao-seed-2-1-lite-260915",
            R.string.settings_help_doubao,
        ),
        KIMI(
            "kimi",
            "https://api.moonshot.cn/v1",
            "kimi-k3",
            R.string.settings_help_kimi,
        );

        companion object {
            fun fromId(id: String?): AiProvider? = entries.firstOrNull { it.id == id }
        }
    }

    var Context.aiProvider: AiProvider
        get() {
            val p = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            AiProvider.fromId(p.getString(KEY_AI_PROVIDER, null))?.let { return it }
            val savedModel = p.getString(KEY_MODEL, "").orEmpty()
            return if (savedModel.startsWith("kimi") || savedModel == LEGACY_MODEL) AiProvider.KIMI
            else AiProvider.DEEPSEEK
        }
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_AI_PROVIDER, value.id).apply()
        }

    var Context.apiBaseUrl: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_API_BASE_URL, "").orEmpty().trim().trimEnd('/')
            .ifBlank { aiProvider.defaultBaseUrl }
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_API_BASE_URL, value.trim().trimEnd('/')).apply()
        }

    var Context.apiKey: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_API_KEY, "").orEmpty().trim()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_API_KEY, value.trim()).apply()
        }

    var Context.model: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODEL, "").orEmpty().trim()
            .let { if (it.isBlank() || it == LEGACY_MODEL) aiProvider.defaultModel else it }
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_MODEL, value.trim()).apply()
        }

    var Context.pgyerApiKey: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PGYER_API_KEY, "").orEmpty().trim()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_PGYER_API_KEY, value.trim()).apply()
        }

    var Context.pgyerAppKey: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PGYER_APP_KEY, "").orEmpty().trim()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_PGYER_APP_KEY, value.trim()).apply()
        }

    /** 墨水屏模式：纯黑白、无动画、音量键翻页。 */
    var Context.einkMode: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_EINK_MODE, false)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_EINK_MODE, value).apply()
        }

    /** 笔记详情页文字缩放（百分比）。 */
    var Context.textZoom: Int
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_TEXT_ZOOM, 100)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_TEXT_ZOOM, value.coerceIn(70, 200)).apply()
        }

    /** 阅读笔记时用实体按键（音量键/翻页键/方向键）整屏翻页。 */
    var Context.keyPaging: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_KEY_PAGING, true)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_KEY_PAGING, value).apply()
        }

    private const val KEY_SYNC_PAIR_CODE = "sync_pair_code"
    private const val KEY_AI_EFFORT = "ai_effort"
    private const val KEY_AI_ELI5 = "ai_eli5"
    private const val KEY_AI_DIAGRAM = "ai_diagram"
    private const val KEY_AI_ENABLED = "ai_enabled"

    /** AI 整理总开关：关闭后新分享只存原文，批量刷新/自动补漏/周报全部暂停。 */
    var Context.aiEnabled: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AI_ENABLED, true)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AI_ENABLED, value).apply()
        }

    /** AI 整理笔记时附带一段"白话解读"（ELI5 风格，大白话讲清核心）。 */
    var Context.aiEli5: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AI_ELI5, true)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AI_ELI5, value).apply()
        }

    /** AI 整理笔记时附带"一图看懂"SVG 简易框图。 */
    var Context.aiDiagram: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AI_DIAGRAM, true)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AI_DIAGRAM, value).apply()
        }

    /** AI 整理笔记的推理档位：low=快速 / medium=均衡 / high=深度（仅 kimi-k3 系列生效）。 */
    var Context.aiEffort: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_AI_EFFORT, "low").orEmpty()
            .let { if (it == "low" || it == "medium" || it == "high") it else "low" }
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_AI_EFFORT, value).apply()
        }

    private const val KEY_SYNC_SERVER_ON = "sync_server_on"
    private const val KEY_SYNC_HOST = "sync_host"
    private const val KEY_SYNC_CODE = "sync_code"
    private const val KEY_SYNC_LAST_AT = "sync_last_at"
    private const val KEY_SYNC_AUTO_LAUNCH = "sync_auto_launch"
    private const val KEY_HOME_FEED = "home_feed_mode"

    /** 本机作为同步服务器的配对码（首次读取时自动生成 6 位数字并持久化）。 */
    var Context.syncPairCode: String
        get() {
            val p = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            var v = p.getString(KEY_SYNC_PAIR_CODE, "").orEmpty()
            if (v.length != 6 || v.any { !it.isDigit() }) {
                v = (100000 + java.util.Random().nextInt(900000)).toString()
                p.edit().putString(KEY_SYNC_PAIR_CODE, v).apply()
            }
            return v
        }
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SYNC_PAIR_CODE, value.trim()).apply()
        }

    /** 本机是否常驻开启同步服务（App 启动时自动拉起）。 */
    var Context.syncServerOn: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SYNC_SERVER_ON, false)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SYNC_SERVER_ON, value).apply()
        }

    /** 接收端保存的手机 IP。 */
    var Context.syncHost: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SYNC_HOST, "").orEmpty()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SYNC_HOST, value.trim()).apply()
        }

    /** 接收端保存的配对码。 */
    var Context.syncCode: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SYNC_CODE, "").orEmpty()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SYNC_CODE, value.trim()).apply()
        }

    /** 上次同步完成时间（毫秒）。 */
    var Context.syncLastAt: Long
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_SYNC_LAST_AT, 0L)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_SYNC_LAST_AT, value).apply()
        }

    /** 打开 App 时（WiFi 下）自动从手机同步一次。 */
    var Context.syncAutoLaunch: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SYNC_AUTO_LAUNCH, true)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SYNC_AUTO_LAUNCH, value).apply()
        }

    /** 首页模式：true=推荐流（竖滑卡片），false=列表。 */
    var Context.homeFeedMode: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HOME_FEED, true)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_HOME_FEED, value).apply()
        }

    private const val KEY_SITE_URL = "site_url"
    private const val KEY_BLOG_TOKEN = "blog_token"
    private const val KEY_BACKUP_FOLDER_URI = "backup_folder_uri"
    private const val KEY_AUTO_BACKUP_ON = "auto_backup_on"
    private const val KEY_BACKUP_LAST_AT = "backup_last_at"

    var Context.siteUrl: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SITE_URL, DEFAULT_SITE_URL).orEmpty()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SITE_URL, normalizeSiteUrl(value)).apply()
        }

    var Context.blogToken: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BLOG_TOKEN, "").orEmpty().trim()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_BLOG_TOKEN, value.trim()).apply()
        }

    /** 自动备份目标文件夹（SAF 树 Uri），空表示未选择。 */
    var Context.backupFolderUri: String
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BACKUP_FOLDER_URI, "").orEmpty().trim()
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_BACKUP_FOLDER_URI, value.trim()).apply()
        }

    var Context.autoBackupOn: Boolean
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_BACKUP_ON, false)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_BACKUP_ON, value).apply()
        }

    var Context.backupLastAt: Long
        get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_BACKUP_LAST_AT, 0L)
        set(value) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_BACKUP_LAST_AT, value).apply()
        }

    fun normalizeSiteUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) trimmed else "https://$trimmed"
    }
}
