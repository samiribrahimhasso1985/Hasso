package com.fx3studio.aicore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** JSON schema of [ProviderRecommendation] in the dialects each provider accepts. */
object RecommendationSchema {
    private fun enumOf(vararg v: String) = buildJsonArray { v.forEach { add(JsonPrimitive(it)) } }
    private val categories = RecCategory.entries.map { it.name.lowercase() }.toTypedArray()
    private val actionTypes = ActionType.entries.map { it.name.lowercase() }.toTypedArray()

    enum class Dialect { JSON_SCHEMA_STRICT, OPENAPI_GEMINI, ANTHROPIC_TOOL }

    fun schema(d: Dialect): JsonObject {
        val strict = d == Dialect.JSON_SCHEMA_STRICT
        fun obj(props: JsonObject, required: List<String>) = buildJsonObject {
            put("type", if (d == Dialect.OPENAPI_GEMINI) "OBJECT" else "object")
            put("properties", props)
            putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            if (strict) put("additionalProperties", false)
        }
        fun t(type: String) = if (d == Dialect.OPENAPI_GEMINI) type.uppercase() else type
        fun str(desc: String? = null, enum: JsonArray? = null) = buildJsonObject {
            put("type", t("string")); if (desc != null) put("description", desc); if (enum != null) put("enum", enum)
        }
        val quality = obj(buildJsonObject {
            put("score", buildJsonObject { put("type", t("integer")); put("description", "0-100 overall technical quality") })
            put("sharpness", str("short description"))
            put("exposure", str("short description"))
        }, listOf("score", "sharpness", "exposure"))
        val rec = obj(buildJsonObject {
            put("category", str(enum = enumOf(*categories)))
            put("title", str())
            put("description", str())
            put("priority", str(enum = enumOf("high", "medium", "low")))
            put("confidence", buildJsonObject { put("type", t("number")); put("description", "your own confidence 0.0-1.0") })
            put("action_type", str(enum = enumOf(*actionTypes)))
            put("action_value", str("filter id, background id, or edits like exposure=0.3;contrast=0.1; empty if none"))
        }, listOf("category", "title", "description", "priority", "confidence", "action_type", "action_value"))
        return obj(buildJsonObject {
            put("provider", str())
            put("task", str())
            put("image_quality", quality)
            putJsonObject("recommendations") { put("type", t("array")); put("items", rec) }
            putJsonObject("limitations") { put("type", t("array")); put("items", str()) }
        }, listOf("provider", "task", "image_quality", "recommendations", "limitations"))
    }
}

object PromptBuilder {
    const val SYSTEM = "You are an expert studio portrait photography director assisting a professional photographer. " +
        "Be specific, practical and honest. Never suggest changing a person's facial identity, body shape or ethnicity. " +
        "If you cannot judge something from the image, say so in 'limitations' instead of guessing. " +
        "Confidence values are your own subjective estimate. Respond ONLY with data matching the required JSON schema."

    fun user(req: AiRequest, provider: ProviderId): String = buildString {
        append("Task: ").append(req.task.wire).append(". ").append(req.task.instruction).append('\n')
        append("Set \"provider\" to \"").append(provider.wireName).append("\" and \"task\" to \"").append(req.task.wire).append("\".\n")
        append("Return 3 to 8 recommendations ordered by importance.\n")
        if (req.context.filterIds.isNotEmpty()) append("Allowed filter ids for action_type=filter: ").append(req.context.filterIds.joinToString()).append('\n')
        if (req.context.backgroundIds.isNotEmpty()) append("Allowed background ids for action_type=background: ").append(req.context.backgroundIds.joinToString()).append('\n')
        append("Allowed edit keys for action_type=edit (values -1..1, exposure in EV -2..2): exposure, contrast, highlights, shadows, temperature, tint, saturation, vibrance, clarity, sharpness, vignette.\n")
        if (req.context.notes.isNotBlank()) append("Photographer notes: ").append(req.context.notes.take(1000)).append('\n')
        if (req.userPrompt.isNotBlank()) append("Additional request: ").append(req.userPrompt.take(2000)).append('\n')
        if (req.image == null) append("No image is attached; base your answer on the notes only and state this in limitations.\n")
    }
}

data class ValidationResult(val value: ProviderRecommendation?, val errors: List<String>, val warnings: List<String>)

/** Validates provider output against the contract. Invalid output is rejected, not repaired silently. */
object ResponseValidator {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = false }

    /** Extracts a JSON object from model text (handles ```json fences and leading prose). */
    fun extractJson(text: String): String? {
        val t = text.trim()
        val fenced = Regex("```(?:json)?\\s*(\\{.*})\\s*```", RegexOption.DOT_MATCHES_ALL).find(t)?.groupValues?.get(1)
        if (fenced != null) return fenced
        val start = t.indexOf('{'); val end = t.lastIndexOf('}')
        return if (start >= 0 && end > start) t.substring(start, end + 1) else null
    }

    fun validate(raw: String, provider: ProviderId, task: AiTask, allowedFilters: Set<String> = emptySet(), allowedBackgrounds: Set<String> = emptySet()): ValidationResult {
        val text = extractJson(raw) ?: return ValidationResult(null, listOf("No JSON object in response"), emptyList())
        val el = runCatching { Json.parseToJsonElement(text) }.getOrElse { return ValidationResult(null, listOf("Malformed JSON: ${it.message?.take(120)}"), emptyList()) }
        return validate(el, provider, task, allowedFilters, allowedBackgrounds)
    }

    fun validate(el: JsonElement, provider: ProviderId, task: AiTask, allowedFilters: Set<String> = emptySet(), allowedBackgrounds: Set<String> = emptySet()): ValidationResult {
        val obj = el as? JsonObject ?: return ValidationResult(null, listOf("Response is not a JSON object"), emptyList())
        val decoded = runCatching { json.decodeFromJsonElement<ProviderRecommendation>(obj) }
            .getOrElse { return ValidationResult(null, listOf("Schema mismatch: ${it.message?.lineSequence()?.firstOrNull()?.take(160)}"), emptyList()) }
        val errors = mutableListOf<String>(); val warnings = mutableListOf<String>()
        if (decoded.imageQuality.score !in 0..100) errors += "image_quality.score out of range 0..100: ${decoded.imageQuality.score}"
        if (decoded.recommendations.isEmpty()) errors += "No recommendations"
        if (decoded.recommendations.size > 20) errors += "Too many recommendations (${decoded.recommendations.size})"
        decoded.recommendations.forEachIndexed { i, r ->
            if (r.confidence.isNaN() || r.confidence < 0.0 || r.confidence > 1.0) errors += "recommendations[$i].confidence out of range 0..1"
            if (r.title.isBlank()) errors += "recommendations[$i].title empty"
            if (r.description.length > 4000) errors += "recommendations[$i].description too long"
            when (r.actionType) {
                ActionType.FILTER -> if (allowedFilters.isNotEmpty() && r.actionValue !in allowedFilters) warnings += "recommendations[$i]: unknown filter '${r.actionValue}' – action ignored"
                ActionType.BACKGROUND -> if (allowedBackgrounds.isNotEmpty() && r.actionValue !in allowedBackgrounds) warnings += "recommendations[$i]: unknown background '${r.actionValue}' – action ignored"
                ActionType.EDIT -> if (EditActionParser.parse(r.actionValue).isEmpty()) warnings += "recommendations[$i]: unparseable edit '${r.actionValue}' – action ignored"
                ActionType.NONE -> {}
            }
        }
        if (decoded.provider.lowercase() != provider.wireName) warnings += "Response labelled provider '${decoded.provider}', recorded as '${provider.wireName}'"
        if (decoded.task != task.wire) warnings += "Response labelled task '${decoded.task}', recorded as '${task.wire}'"
        if (errors.isNotEmpty()) return ValidationResult(null, errors, warnings)
        // Neutralise actions we cannot apply instead of guessing.
        val cleaned = decoded.copy(
            provider = provider.wireName, task = task.wire,
            recommendations = decoded.recommendations.map { r ->
                val bad = (r.actionType == ActionType.FILTER && allowedFilters.isNotEmpty() && r.actionValue !in allowedFilters) ||
                    (r.actionType == ActionType.BACKGROUND && allowedBackgrounds.isNotEmpty() && r.actionValue !in allowedBackgrounds) ||
                    (r.actionType == ActionType.EDIT && EditActionParser.parse(r.actionValue).isEmpty())
                if (bad) r.copy(actionType = ActionType.NONE, actionValue = "") else r
            },
        )
        return ValidationResult(cleaned, emptyList(), warnings)
    }
}

/** Parses "exposure=0.3;contrast=-0.1" into clamped edit adjustments. */
object EditActionParser {
    val KEYS = setOf("exposure", "contrast", "highlights", "shadows", "temperature", "tint", "saturation", "vibrance", "clarity", "sharpness", "vignette")
    fun parse(s: String): Map<String, Float> = s.split(';', ',').mapNotNull { part ->
        val kv = part.split('=', ':').map { it.trim() }
        if (kv.size != 2) return@mapNotNull null
        val key = kv[0].lowercase(); val v = kv[1].toFloatOrNull() ?: return@mapNotNull null
        if (key !in KEYS || v.isNaN()) null else key to if (key == "exposure") v.coerceIn(-2f, 2f) else v.coerceIn(-1f, 1f)
    }.toMap()
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonElement.objOrNull(): JsonObject? = this as? JsonObject
@Suppress("unused") internal fun JsonElement.asObj() = jsonObject
