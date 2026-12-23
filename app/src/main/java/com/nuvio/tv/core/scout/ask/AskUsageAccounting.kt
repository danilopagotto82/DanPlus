package com.nuvio.tv.core.scout.ask

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException

/** No production proof adapter has been homologated. No caller can turn this into a paid request. */
internal class AskBudgetBlockedException : IOException("AI cost not verified")

/** Counts as reported, not a quotation or billing record. Null means unavailable. */
internal data class AskMeasuredUsage(
    val input: Long, val output: Long, val total: Long?,
    val cachedInput: Long? = null, val reasoning: Long? = null,
    val cacheWrite: Long? = null
)

internal object AskUsageAccounting {
    fun parse(format: AskFormat, body: String): AskMeasuredUsage? = runCatching {
        val root = Json.parseToJsonElement(body) as JsonObject
        val usage = root[if (format == AskFormat.GEMINI) "usageMetadata" else "usage"] as JsonObject
        fun number(obj: JsonObject, key: String): Long? {
            if (!obj.containsKey(key)) return null
            val value = obj[key] as? JsonPrimitive ?: error("Malformed usage")
            require(!value.isString)
            return requireNotNull(value.longOrNull).also { require(it >= 0) }
        }
        fun required(key: String) = requireNotNull(number(usage, key))
        fun detail(key: String, field: String): Long? {
            if (!usage.containsKey(key)) return null
            return number(usage[key] as JsonObject, field)
        }
        when (format) {
            AskFormat.OPENAI -> {
                val input = required("prompt_tokens")
                val output = required("completion_tokens")
                val total = required("total_tokens")
                val cache = detail("prompt_tokens_details", "cached_tokens")
                val reasoning = detail("completion_tokens_details", "reasoning_tokens")
                require(Math.addExact(input, output) == total)
                require(cache == null || cache <= input)
                require(reasoning == null || reasoning <= output)
                AskMeasuredUsage(input, output, total, cache, reasoning)
            }
            AskFormat.GEMINI -> {
                val input = required("promptTokenCount")
                val candidates = required("candidatesTokenCount")
                val total = required("totalTokenCount")
                val cache = number(usage, "cachedContentTokenCount")
                val thoughts = number(usage, "thoughtsTokenCount")
                val output = Math.addExact(candidates, thoughts ?: 0L)
                require(Math.addExact(input, output) == total)
                require(cache == null || cache <= input)
                AskMeasuredUsage(input, output, total, cache, thoughts)
            }
            AskFormat.CLAUDE -> {
                val input = required("input_tokens")
                val output = required("output_tokens")
                val read = number(usage, "cache_read_input_tokens")
                val write = number(usage, "cache_creation_input_tokens")
                // Anthropic reports these input categories separately; do not assume absent cache counts are zero.
                val fullInput = Math.addExact(Math.addExact(input, read ?: 0L), write ?: 0L)
                val total = if (read != null && write != null) Math.addExact(fullInput, output) else null
                AskMeasuredUsage(fullInput, output, total, read, cacheWrite = write)
            }
        }
    }.getOrNull()
}

/** Session-only aggregate. No prompt, credential, URL, profile name or response body is retained. */
internal data class AskUsageTotals(val measured: Long = 0, val unknown: Long = 0, val reportedTotal: Long = 0)
internal class AskUsageMeter {
    private val totals = mutableMapOf<AskProvider, AskUsageTotals>()
    @Synchronized fun record(provider: AskProvider, usage: AskMeasuredUsage?) {
        val before = totals[provider] ?: AskUsageTotals()
        val total = usage?.total
        totals[provider] = if (total == null) before.copy(unknown = plus(before.unknown, 1))
            else before.copy(measured = plus(before.measured, 1), reportedTotal = plus(before.reportedTotal, total))
    }
    @Synchronized fun snapshot(): Map<AskProvider, AskUsageTotals> = totals.toMap()
    private fun plus(a: Long, b: Long): Long = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
