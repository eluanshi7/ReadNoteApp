package com.readnote.app.ai

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AiGovernor {
    const val BACKGROUND_DAILY_TOKENS = 300_000L
    const val MAX_CONCURRENCY = 2
    private const val PREFS = "ai_governor"

    enum class Pause { NONE, QUOTA, AUTH }

    data class Usage(
        val day: String,
        val requests: Int,
        val promptTokens: Long,
        val completionTokens: Long,
    )

    private val lock = Mutex()
    @Volatile private var limit = 1
    @Volatile private var active = 0
    @Volatile private var successStreak = 0

    private fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun backgroundBudgetExceeded(c: Context): Boolean {
        val u = usageToday(c)
        return u.promptTokens + u.completionTokens >= BACKGROUND_DAILY_TOKENS
    }

    fun cooldownUntil(c: Context): Long = prefs(c).getLong("cooldown_until", 0L)

    fun cooldownRemainingMs(c: Context): Long =
        (cooldownUntil(c) - System.currentTimeMillis()).coerceAtLeast(0L)

    fun pause(c: Context): Pause =
        runCatching { Pause.valueOf(prefs(c).getString("pause", "NONE")!!) }.getOrDefault(Pause.NONE)

    fun pauseMessage(c: Context): String = prefs(c).getString("pause_msg", "").orEmpty()

    fun concurrency(): Int = limit

    fun usageToday(c: Context): Usage {
        val p = prefs(c)
        val day = today()
        return if (p.getString("usage_day", "") == day) {
            Usage(day, p.getInt("usage_req", 0), p.getLong("usage_in", 0L), p.getLong("usage_out", 0L))
        } else Usage(day, 0, 0L, 0L)
    }

    fun onSuccess(c: Context, promptTokens: Long, completionTokens: Long) {
        successStreak++
        if (successStreak >= 3 && limit < MAX_CONCURRENCY) {
            limit++
            successStreak = 0
        }
        addUsage(c, promptTokens, completionTokens)
    }

    fun onRateLimit(c: Context, retryAfterSec: Long) {
        limit = 1
        successStreak = 0
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val streak = if (now - p.getLong("last_429", 0L) < 600_000L) p.getInt("streak_429", 0) + 1 else 1
        val backoffSec = maxOf((30L shl (streak - 1).coerceAtMost(5)).coerceAtMost(900L), retryAfterSec.coerceIn(0L, 900L))
        p.edit()
            .putLong("cooldown_until", now + backoffSec * 1000L)
            .putLong("last_429", now)
            .putInt("streak_429", streak)
            .apply()
        addUsage(c, 0L, 0L)
    }

    fun onPause(c: Context, kind: Pause, message: String) {
        prefs(c).edit().putString("pause", kind.name).putString("pause_msg", message).apply()
    }

    fun resume(c: Context) {
        prefs(c).edit()
            .putString("pause", "NONE")
            .putString("pause_msg", "")
            .putLong("cooldown_until", 0L)
            .putInt("streak_429", 0)
            .apply()
        limit = 1
        successStreak = 0
    }

    suspend fun <T> withPermit(
        c: Context,
        maxWaitMs: Long = 90_000L,
        block: suspend () -> T,
    ): T {
        val start = System.currentTimeMillis()
        while (true) {
            when (pause(c)) {
                Pause.QUOTA -> throw AiQuotaException(
                    pauseMessage(c).ifBlank { "Kimi 余额不足或额度已用完，AI 整理已暂停" }
                )
                Pause.AUTH -> throw AiAuthException(
                    pauseMessage(c).ifBlank { "API Key 无效，AI 整理已暂停" }
                )
                Pause.NONE -> {
                    val cooldownMs = cooldownRemainingMs(c)
                    val elapsed = System.currentTimeMillis() - start
                    if (cooldownMs > 0) {
                        if (elapsed + cooldownMs > maxWaitMs) {
                            throw AiRateLimitException(cooldownMs / 1000 + 1, "AI 限流冷却中")
                        }
                        delay(minOf(cooldownMs, 5000L))
                        continue
                    }
                    val acquired = lock.withLock {
                        if (active < limit) {
                            active++
                            true
                        } else false
                    }
                    if (acquired) {
                        try {
                            return block()
                        } finally {
                            lock.withLock { active-- }
                        }
                    }
                    if (System.currentTimeMillis() - start > maxWaitMs) {
                        throw AiRateLimitException(10L, "AI 请求排队中")
                    }
                    delay(400L)
                }
            }
        }
    }

    private fun addUsage(c: Context, inTok: Long, outTok: Long) {
        val u = usageToday(c)
        prefs(c).edit()
            .putString("usage_day", u.day)
            .putInt("usage_req", u.requests + 1)
            .putLong("usage_in", u.promptTokens + inTok)
            .putLong("usage_out", u.completionTokens + outTok)
            .apply()
    }

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
