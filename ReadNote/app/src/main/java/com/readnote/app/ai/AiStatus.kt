package com.readnote.app.ai

import android.content.Context
import com.readnote.app.R
import java.util.Locale

object AiStatus {

    fun line(c: Context): String? {
        val stats = AiQueue.stats(c)
        val waiting = stats.waiting + stats.running
        if (AiGovernor.pause(c) != AiGovernor.Pause.NONE) {
            val msg = AiGovernor.pauseMessage(c).ifBlank { "—" }
            return c.getString(R.string.ai_status_paused, msg)
        }
        if (waiting == 0) return null
        if (AiGovernor.backgroundBudgetExceeded(c) && stats.share == 0 && stats.running == 0) {
            return c.getString(R.string.ai_status_budget, waiting)
        }
        val cooldownMs = AiGovernor.cooldownRemainingMs(c)
        if (cooldownMs > 0) {
            return c.getString(R.string.ai_status_cooldown, (cooldownMs / 1000 + 1).toInt(), waiting)
        }
        val running = if (stats.running > 0) c.getString(R.string.ai_status_running, stats.running) else ""
        return c.getString(R.string.ai_status_queue, stats.waiting, running)
    }

    fun detail(c: Context): String {
        val usage = AiGovernor.usageToday(c)
        val parts = mutableListOf<String>()
        line(c)?.let { parts += it }
        parts += c.getString(
            R.string.ai_status_usage,
            usage.requests,
            fmt(usage.promptTokens),
            fmt(usage.completionTokens),
        )
        val failed = AiQueue.stats(c).failed
        if (failed > 0) parts += c.getString(R.string.ai_status_failed, failed)
        return parts.joinToString("\n")
    }

    private fun fmt(n: Long): String =
        if (n >= 10000) String.format(Locale.US, "%.1f 万", n / 10000.0) else n.toString()
}
