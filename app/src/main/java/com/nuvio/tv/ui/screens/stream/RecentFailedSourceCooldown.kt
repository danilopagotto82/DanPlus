package com.nuvio.tv.ui.screens.stream

import java.util.concurrent.ConcurrentHashMap

/**
 * SRC-05: Registro leve em memória com expiração de 6 horas para rebaixar temporariamente
 * fontes que falharam recentemente ao abrir, evitando insistir em links ruins.
 */
internal object RecentFailedSourceCooldown {
    const val COOLDOWN_MS: Long = 6L * 60L * 60L * 1000L

    private val failedAtMs = ConcurrentHashMap<String, Long>()

    fun recordFailure(sourceKey: String?, nowMs: Long = System.currentTimeMillis()) {
        val key = sourceKey?.trim()?.takeIf(String::isNotBlank) ?: return
        failedAtMs[key] = nowMs
    }

    fun clearFailure(sourceKey: String?) {
        val key = sourceKey?.trim()?.takeIf(String::isNotBlank) ?: return
        failedAtMs.remove(key)
    }

    fun isCoolingDown(sourceKey: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        val key = sourceKey?.trim()?.takeIf(String::isNotBlank) ?: return false
        val failedAt = failedAtMs[key] ?: return false
        if (nowMs - failedAt >= COOLDOWN_MS) {
            failedAtMs.remove(key, failedAt)
            return false
        }
        return true
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) {
        failedAtMs.entries.removeIf { (_, failedAt) -> nowMs - failedAt >= COOLDOWN_MS }
    }
}
