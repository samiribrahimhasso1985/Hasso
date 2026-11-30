package com.fx3studio.backend.usage

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

@Serializable
data class UsageRecord(
    val timestamp: Long,
    val provider: String,
    val model: String,
    val operation: String,
    @SerialName("input_tokens") val inputTokens: Long? = null,
    @SerialName("output_tokens") val outputTokens: Long? = null,
    /** Null when the provider did not report tokens or no price is configured – never estimated after the fact. */
    @SerialName("cost_usd") val costUsd: Double? = null,
    @SerialName("duration_ms") val durationMs: Long,
    val ok: Boolean,
    val error: String? = null,
)

@Serializable
data class UsageSummary(
    val provider: String,
    val model: String,
    val requests: Int,
    val errors: Int,
    @SerialName("input_tokens") val inputTokens: Long,
    @SerialName("output_tokens") val outputTokens: Long,
    /** Sum of known costs only. */
    @SerialName("cost_usd") val costUsd: Double,
    /** Requests whose cost is unknown (so [costUsd] is a lower bound when > 0). */
    @SerialName("requests_without_cost") val requestsWithoutCost: Int,
    @SerialName("avg_duration_ms") val avgDurationMs: Long,
)

/** Append-only JSON-lines usage log. Contains no images, prompts or keys. */
class UsageStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Synchronized fun append(r: UsageRecord) {
        file.parentFile?.mkdirs()
        file.appendText(json.encodeToString(r) + "\n")
    }

    @Synchronized fun records(month: YearMonth? = null): List<UsageRecord> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { runCatching { json.decodeFromString<UsageRecord>(it) }.getOrNull() }.filter {
            month == null || YearMonth.from(Instant.ofEpochMilli(it.timestamp).atZone(ZoneOffset.UTC)) == month
        }
    }

    fun summary(month: YearMonth?): List<UsageSummary> = records(month).groupBy { it.provider to it.model }.map { (k, list) ->
        UsageSummary(
            k.first, k.second, list.size, list.count { !it.ok },
            list.sumOf { it.inputTokens ?: 0 }, list.sumOf { it.outputTokens ?: 0 },
            list.sumOf { it.costUsd ?: 0.0 }, list.count { it.costUsd == null }, list.map { it.durationMs }.average().toLong(),
        )
    }
}
