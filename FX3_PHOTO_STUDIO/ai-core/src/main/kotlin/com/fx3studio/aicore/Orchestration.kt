package com.fx3studio.aicore

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** The 8 selector options of the AI PROVIDER SELECTOR. */
@Serializable
enum class ProviderSelection(val providers: Set<ProviderId>?) {
    @SerialName("claude") CLAUDE_ONLY(setOf(ProviderId.CLAUDE)),
    @SerialName("openai") OPENAI_ONLY(setOf(ProviderId.OPENAI)),
    @SerialName("gemini") GEMINI_ONLY(setOf(ProviderId.GEMINI)),
    @SerialName("claude_openai") CLAUDE_OPENAI(setOf(ProviderId.CLAUDE, ProviderId.OPENAI)),
    @SerialName("claude_gemini") CLAUDE_GEMINI(setOf(ProviderId.CLAUDE, ProviderId.GEMINI)),
    @SerialName("openai_gemini") OPENAI_GEMINI(setOf(ProviderId.OPENAI, ProviderId.GEMINI)),
    @SerialName("all") ALL(ProviderId.entries.toSet()),
    @SerialName("auto") AUTOMATIC(null),
    ;

    /** Operating mode implied by the selection: A manual, B automatic, C collaboration. */
    val mode: OperatingMode get() = when {
        providers == null -> OperatingMode.AUTOMATIC
        providers.size == 1 -> OperatingMode.MANUAL
        else -> OperatingMode.COLLABORATION
    }

    companion object {
        fun of(set: Set<ProviderId>): ProviderSelection = entries.firstOrNull { it.providers == set } ?: ALL
    }
}

enum class OperatingMode { MANUAL, AUTOMATIC, COLLABORATION, FALLBACK }

/** Configurable per-module defaults (e.g. lighting → Claude + Gemini). Not fixed limitations. */
object DirectorDefaults {
    val defaults: Map<AiTask, ProviderSelection> = mapOf(
        AiTask.PHOTO_ANALYSIS to ProviderSelection.AUTOMATIC,
        AiTask.POSE to ProviderSelection.CLAUDE_ONLY,
        AiTask.LIGHTING to ProviderSelection.CLAUDE_GEMINI,
        AiTask.BACKGROUND to ProviderSelection.OPENAI_GEMINI,
        AiTask.FILTER to ProviderSelection.CLAUDE_OPENAI,
        AiTask.COMPOSITION to ProviderSelection.AUTOMATIC,
        AiTask.PHOTO_QUALITY to ProviderSelection.AUTOMATIC,
        AiTask.FINAL_PREPARATION to ProviderSelection.ALL,
    )

    /** Preference order used by automatic routing per task (first = preferred). */
    val autoPreference: Map<AiTask, List<ProviderId>> = mapOf(
        AiTask.PHOTO_ANALYSIS to listOf(ProviderId.CLAUDE, ProviderId.GEMINI, ProviderId.OPENAI),
        AiTask.POSE to listOf(ProviderId.CLAUDE, ProviderId.OPENAI, ProviderId.GEMINI),
        AiTask.LIGHTING to listOf(ProviderId.CLAUDE, ProviderId.GEMINI, ProviderId.OPENAI),
        AiTask.BACKGROUND to listOf(ProviderId.GEMINI, ProviderId.OPENAI, ProviderId.CLAUDE),
        AiTask.FILTER to listOf(ProviderId.OPENAI, ProviderId.CLAUDE, ProviderId.GEMINI),
        AiTask.COMPOSITION to listOf(ProviderId.CLAUDE, ProviderId.OPENAI, ProviderId.GEMINI),
        AiTask.PHOTO_QUALITY to listOf(ProviderId.GEMINI, ProviderId.CLAUDE, ProviderId.OPENAI),
        AiTask.FINAL_PREPARATION to listOf(ProviderId.CLAUDE, ProviderId.OPENAI, ProviderId.GEMINI),
    )
}

// ---------------------------------------------------------------- Cost estimation

@Serializable
data class ModelPricing(
    @SerialName("input_per_mtok_usd") val inputPerMTok: Double,
    @SerialName("output_per_mtok_usd") val outputPerMTok: Double,
)

/**
 * Pricing is supplied by the operator (backend config), never hard-coded, because provider prices change.
 * Without a price entry every cost is reported as unknown (null).
 */
class PricingTable(private val byModel: Map<String, ModelPricing>) {
    fun priceFor(model: String): ModelPricing? = byModel[model]

    fun cost(model: String, usage: Usage): Double? {
        val p = byModel[model] ?: return null
        val inT = usage.inputTokens ?: return null
        val outT = usage.outputTokens ?: return null
        return (inT * p.inputPerMTok + outT * p.outputPerMTok) / 1_000_000.0
    }

    /** Pre-flight estimate: approximate image tokens + prompt chars/4 + max output. Null if price unknown. */
    fun estimate(provider: ProviderId, model: String, imageW: Int?, imageH: Int?, promptChars: Int, maxOutputTokens: Int): Double? {
        val p = byModel[model] ?: return null
        val imageTokens = if (imageW != null && imageH != null) ImageTokenEstimator.estimate(provider, imageW, imageH) else 0
        val input = imageTokens + promptChars / 4 + 400
        return (input * p.inputPerMTok + maxOutputTokens * p.outputPerMTok) / 1_000_000.0
    }

    companion object { val EMPTY = PricingTable(emptyMap()) }
}

/** Documented approximations of image token cost per provider (used ONLY for pre-flight estimates). */
object ImageTokenEstimator {
    fun estimate(provider: ProviderId, w: Int, h: Int): Int = when (provider) {
        // Anthropic: ~ (width * height) / 750 after downscaling to <= 1568 px long edge.
        ProviderId.CLAUDE -> { val s = min(1.0, 1568.0 / max(w, h)); ((w * s) * (h * s) / 750.0).toInt() }
        // OpenAI high detail: fit 2048, shortest side 768, 170 tokens per 512 px tile + 85.
        ProviderId.OPENAI -> {
            var sw = w.toDouble(); var sh = h.toDouble()
            val f1 = min(1.0, 2048.0 / max(sw, sh)); sw *= f1; sh *= f1
            val f2 = min(1.0, 768.0 / min(sw, sh)); sw *= f2; sh *= f2
            (ceil(sw / 512) * ceil(sh / 512) * 170 + 85).toInt()
        }
        // Gemini: 258 tokens per image <= 384 px, otherwise per 768 px tile.
        ProviderId.GEMINI -> if (w <= 384 && h <= 384) 258 else (ceil(w / 768.0) * ceil(h / 768.0) * 258).toInt()
    }
}

// ---------------------------------------------------------------- Routing

data class ProviderStatus(val id: ProviderId, val configured: Boolean, val enabled: Boolean, val healthy: Boolean = true, val model: String = "")

sealed interface RoutingDecision {
    data class Run(val providers: List<ProviderId>, val mode: OperatingMode, val estimatedCostUsd: Double?, val costKnownForAll: Boolean) : RoutingDecision
    data class Blocked(val reason: String, val needsConsentFor: Set<ProviderId> = emptySet()) : RoutingDecision
}

/**
 * Chooses providers. Only providers that are configured, enabled and – when an image is attached – explicitly
 * consented for this request are ever selected. Automatic mode ranks by task preference, health and known cost.
 */
class AiRoutingEngine(private val pricing: PricingTable = PricingTable.EMPTY) {
    fun route(
        selection: ProviderSelection, task: AiTask, statuses: List<ProviderStatus>, consented: Set<ProviderId>,
        hasImage: Boolean, imageW: Int? = null, imageH: Int? = null, promptChars: Int = 2000, maxOutputTokens: Int = 1500,
    ): RoutingDecision {
        val usable = statuses.filter { it.configured && it.enabled }.associateBy { it.id }
        val requested: List<ProviderId> = selection.providers?.toList()?.sortedBy { it.ordinal } ?: run {
            val prefs = DirectorDefaults.autoPreference[task] ?: ProviderId.entries
            val candidates = prefs.filter { it in usable && usable[it]!!.healthy && (!hasImage || it in consented) }
            if (candidates.isEmpty()) {
                val notConsented = prefs.filter { it in usable }.toSet()
                return if (hasImage && notConsented.isNotEmpty()) RoutingDecision.Blocked("Consent required before uploading the photo", notConsented)
                else RoutingDecision.Blocked("No AI provider is configured and enabled")
            }
            // Prefer the cheapest known-price provider among the top two preferences; otherwise keep preference order.
            val top = candidates.take(2)
            val priced = top.mapNotNull { p -> pricing.estimate(p, usable[p]!!.model, imageW, imageH, promptChars, maxOutputTokens)?.let { p to it } }
            listOf(if (priced.size == top.size && priced.isNotEmpty()) priced.minBy { it.second }.first else candidates.first())
        }
        val missing = requested.filter { it !in usable }
        if (missing.isNotEmpty()) return RoutingDecision.Blocked("Not configured or disabled: " + missing.joinToString { it.displayName })
        if (hasImage) {
            val noConsent = requested.filter { it !in consented }.toSet()
            if (noConsent.isNotEmpty()) return RoutingDecision.Blocked("Consent required before uploading the photo", noConsent)
        }
        val estimates = requested.map { pricing.estimate(it, usable[it]!!.model, imageW, imageH, promptChars, maxOutputTokens) }
        val known = estimates.all { it != null }
        val mode = if (selection == ProviderSelection.AUTOMATIC) OperatingMode.AUTOMATIC else selection.mode
        return RoutingDecision.Run(requested, mode, if (known) estimates.sumOf { it!! } else null, known)
    }

    /** Alternatives to offer after a failure (MODE D). The caller must ask the user; nothing runs automatically. */
    fun fallbackCandidates(failed: ProviderId, statuses: List<ProviderStatus>): List<ProviderId> =
        statuses.filter { it.id != failed && it.configured && it.enabled && it.healthy }.map { it.id }
}

// ---------------------------------------------------------------- Orchestrator

@Serializable
data class CollaborationResult(
    val task: AiTask,
    val mode: OperatingMode,
    val outcomes: List<ProviderOutcome>,
    val report: ConsolidatedReport?,
    /** Offered to the user when a provider failed. Never executed automatically. */
    @SerialName("fallback_candidates") val fallbackCandidates: List<ProviderId> = emptyList(),
)

class MultiAiOrchestrator(
    private val providers: Map<ProviderId, AiProvider>,
    private val router: AiRoutingEngine,
    private val merger: RecommendationMerger = RecommendationMerger(),
) {
    fun statuses(enabled: Set<ProviderId> = ProviderId.entries.toSet()) = ProviderId.entries.map { id ->
        val p = providers[id]
        ProviderStatus(id, p?.isConfigured == true, id in enabled, model = p?.model ?: "")
    }

    /** Runs the routed providers in parallel. Consent is re-checked here (defence in depth). */
    suspend fun run(request: AiRequest, providerIds: List<ProviderId>, consented: Set<ProviderId>, mode: OperatingMode, enabled: Set<ProviderId> = ProviderId.entries.toSet()): CollaborationResult {
        val outcomes = coroutineScope {
            providerIds.distinct().map { id ->
                async {
                    val p = providers[id]
                    when {
                        p == null || !p.isConfigured -> ProviderOutcome(id, p?.model ?: "", error = AiError(AiErrorKind.NOT_CONFIGURED, "${id.displayName} is not configured on the server"))
                        id !in enabled -> ProviderOutcome(id, p.model, error = AiError(AiErrorKind.DISABLED, "${id.displayName} is disabled"))
                        request.image != null && id !in consented -> ProviderOutcome(id, p.model, error = AiError(AiErrorKind.CONSENT_MISSING, "No consent to send the photo to ${id.displayName}"))
                        else -> p.analyze(request)
                    }
                }
            }.awaitAll()
        }
        val ok = outcomes.mapNotNull { it.recommendation }
        val failed = outcomes.filter { !it.ok }.map { it.provider }
        val fallback = if (failed.isNotEmpty()) {
            val st = statuses(enabled)
            failed.flatMap { router.fallbackCandidates(it, st) }.filter { it !in providerIds }.distinct()
        } else emptyList()
        return CollaborationResult(request.task, mode, outcomes, if (ok.isNotEmpty()) merger.merge(ok) else null, fallback)
    }
}
