package com.fx3studio.aicore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SourcedRecommendation(val provider: String, val recommendation: Recommendation)

@Serializable
enum class AgreementKind {
    /** Two or more providers made essentially the same recommendation. */
    @SerialName("agreement") AGREEMENT,
    /** Only one provider made this recommendation. */
    @SerialName("single_provider") SINGLE_PROVIDER,
    /** Providers recommend opposite directions in the same category. */
    @SerialName("conflict") CONFLICT,
}

@Serializable
data class RecommendationGroup(
    val id: String,
    val category: RecCategory,
    val kind: AgreementKind,
    val items: List<SourcedRecommendation>,
    val providers: List<String>,
    /** Highest priority among items (no averaging of subjective confidences into a fake "consensus"). */
    val priority: Priority,
    val note: String,
)

@Serializable
data class QualitySummary(
    val scores: Map<String, Int>,
    val min: Int,
    val max: Int,
    /** True when providers' quality scores differ by more than 20 points. */
    val disagree: Boolean,
)

@Serializable
data class ConsolidatedReport(
    val providers: List<String>,
    val quality: QualitySummary,
    val groups: List<RecommendationGroup>,
    val limitations: Map<String, List<String>>,
    val disclaimer: String = "Confidence values are self-reported by each AI model and are not objective measurements.",
)

/**
 * Compares structured recommendations from several providers. Matching uses category + word overlap; opposing
 * adjustments (e.g. "warmer" vs "cooler") are reported as conflicts. Nothing is invented: unmatched suggestions are
 * kept as provider-specific items and disagreements are shown as such.
 */
class RecommendationMerger(private val similarityThreshold: Double = 0.28) {
    private val stop = setOf("the", "a", "an", "and", "or", "to", "of", "in", "on", "for", "with", "by", "is", "it", "this", "that", "be",
        "more", "less", "slightly", "use", "add", "try", "your", "their", "subject", "photo", "image", "at", "from", "as", "should", "can")
    private val opposites = listOf(
        setOf("increase", "raise", "brighten", "brighter", "lift", "boost") to setOf("decrease", "reduce", "lower", "darken", "darker", "cut"),
        setOf("warmer", "warm", "warmth") to setOf("cooler", "cool", "colder"),
        setOf("left") to setOf("right"),
        setOf("higher", "up", "above") to setOf("lower", "down", "below"),
        setOf("tighter", "closer", "tight") to setOf("wider", "looser", "wide"),
        setOf("softer", "diffuse", "diffused") to setOf("harder", "harsh", "specular"),
    )

    fun tokens(r: Recommendation): Set<String> = (r.title + " " + r.description).lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 && it !in stop }.map { it.removeSuffix("s") }.toSet()

    fun similarity(a: Recommendation, b: Recommendation): Double {
        if (a.category != b.category) return 0.0
        if (a.actionType != ActionType.NONE && a.actionType == b.actionType && a.actionValue.isNotBlank() && a.actionValue == b.actionValue) return 1.0
        val ta = tokens(a); val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        return ta.intersect(tb).size.toDouble() / ta.union(tb).size
    }

    private fun direction(r: Recommendation, pair: Pair<Set<String>, Set<String>>): Int {
        val words = (r.title + " " + r.description).lowercase().split(Regex("[^\\p{L}]+")).toSet()
        val pos = words.any { it in pair.first }; val neg = words.any { it in pair.second }
        return when { pos && !neg -> 1; neg && !pos -> -1; else -> 0 }
    }

    fun conflicts(a: Recommendation, b: Recommendation): Boolean {
        if (a.category != b.category) return false
        if (a.actionType == ActionType.EDIT && b.actionType == ActionType.EDIT) {
            val ea = EditActionParser.parse(a.actionValue); val eb = EditActionParser.parse(b.actionValue)
            if (ea.keys.intersect(eb.keys).any { k -> ea[k]!! * eb[k]!! < 0f }) return true
        }
        val sharedTopic = tokens(a).intersect(tokens(b)).isNotEmpty()
        return sharedTopic && opposites.any { p -> val da = direction(a, p); val db = direction(b, p); da != 0 && db != 0 && da != db }
    }

    fun merge(results: List<ProviderRecommendation>): ConsolidatedReport {
        val all = results.flatMap { pr -> pr.recommendations.map { SourcedRecommendation(pr.provider, it) } }
        val used = BooleanArray(all.size)
        val groups = mutableListOf<RecommendationGroup>()
        var n = 0
        // 1) conflicts across providers
        for (i in all.indices) for (j in i + 1 until all.size) {
            if (used[i] || used[j] || all[i].provider == all[j].provider) continue
            if (conflicts(all[i].recommendation, all[j].recommendation)) {
                used[i] = true; used[j] = true
                groups += group("g${n++}", AgreementKind.CONFLICT, listOf(all[i], all[j]), "Providers disagree – review and choose one.")
            }
        }
        // 2) agreements: greedy clustering of similar items from different providers
        for (i in all.indices) {
            if (used[i]) continue
            val cluster = mutableListOf(all[i]); used[i] = true
            for (j in i + 1 until all.size) {
                if (used[j] || cluster.any { it.provider == all[j].provider }) continue
                if (cluster.any { similarity(it.recommendation, all[j].recommendation) >= similarityThreshold }) { cluster += all[j]; used[j] = true }
            }
            groups += if (cluster.size > 1) group("g${n++}", AgreementKind.AGREEMENT, cluster, "Suggested independently by ${cluster.size} providers.")
            else group("g${n++}", AgreementKind.SINGLE_PROVIDER, cluster, "Only ${cluster[0].provider} suggested this.")
        }
        val scores = results.associate { it.provider to it.imageQuality.score }
        val ordered = groups.sortedWith(compareBy<RecommendationGroup>({ it.kind.ordinal }, { it.priority.ordinal }, { -it.providers.size }))
        return ConsolidatedReport(
            providers = results.map { it.provider },
            quality = QualitySummary(scores, scores.values.minOrNull() ?: 0, scores.values.maxOrNull() ?: 0, (scores.values.maxOrNull() ?: 0) - (scores.values.minOrNull() ?: 0) > 20),
            groups = ordered,
            limitations = results.associate { it.provider to it.limitations },
        )
    }

    private fun group(id: String, kind: AgreementKind, items: List<SourcedRecommendation>, note: String) = RecommendationGroup(
        id, items.first().recommendation.category, kind, items, items.map { it.provider }.distinct(),
        items.minOf { it.recommendation.priority.ordinal }.let { Priority.entries[it] }, note,
    )
}
