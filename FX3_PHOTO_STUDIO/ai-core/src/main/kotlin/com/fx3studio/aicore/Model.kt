package com.fx3studio.aicore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ProviderId(val displayName: String, val vendor: String) {
    @SerialName("claude") CLAUDE("CLAUDE", "Anthropic"),
    @SerialName("openai") OPENAI("CHATGPT", "OpenAI"),
    @SerialName("gemini") GEMINI("GEMINI", "Google"),
    ;

    val wireName: String get() = name.lowercase()

    companion object {
        fun fromWire(s: String): ProviderId? = entries.firstOrNull { it.wireName == s.lowercase() }
    }
}

/** The AI Studio Director modules. */
@Serializable
enum class AiTask(val wire: String, val instruction: String) {
    @SerialName("photo_analysis") PHOTO_ANALYSIS("photo_analysis", "Analyse the photograph overall: technical quality, lighting, pose, composition, background and colour."),
    @SerialName("pose") POSE("pose", "Direct the subject's pose: posture, head angle, hands, shoulders, expression. Give concrete, respectful instructions the photographer can say to the subject."),
    @SerialName("lighting") LIGHTING("lighting", "Analyse the studio lighting: key/fill ratio, direction, catchlights, shadows, colour temperature. Recommend concrete light placement or power changes."),
    @SerialName("background") BACKGROUND("background", "Assess the background and recommend suitable replacement backgrounds from the allowed background ids, explaining why they fit the subject, clothing and lighting."),
    @SerialName("filter") FILTER("filter", "Recommend colour grading: choose filters from the allowed filter ids and/or small edit adjustments."),
    @SerialName("composition") COMPOSITION("composition", "Analyse framing and composition: crop, headroom, rule of thirds, horizon, distractions."),
    @SerialName("photo_quality") PHOTO_QUALITY("photo_quality", "Assess technical quality: focus on the eyes, motion blur, noise, exposure, clipping, white balance."),
    @SerialName("final_preparation") FINAL_PREPARATION("final_preparation", "Prepare the photograph for delivery/print: remaining retouching, crop for print sizes, final colour, sharpening."),
    ;

    companion object { fun fromWire(s: String) = entries.firstOrNull { it.wire == s } }
}

@Serializable
enum class RecCategory {
    @SerialName("lighting") LIGHTING, @SerialName("pose") POSE, @SerialName("background") BACKGROUND,
    @SerialName("filter") FILTER, @SerialName("composition") COMPOSITION, @SerialName("exposure") EXPOSURE,
    @SerialName("color") COLOR, @SerialName("retouch") RETOUCH, @SerialName("quality") QUALITY, @SerialName("other") OTHER,
}

@Serializable
enum class Priority { @SerialName("high") HIGH, @SerialName("medium") MEDIUM, @SerialName("low") LOW }

@Serializable
enum class ActionType { @SerialName("none") NONE, @SerialName("filter") FILTER, @SerialName("edit") EDIT, @SerialName("background") BACKGROUND }

@Serializable
data class ImageQuality(
    val score: Int,
    val sharpness: String,
    val exposure: String,
)

@Serializable
data class Recommendation(
    val category: RecCategory,
    val title: String,
    val description: String,
    val priority: Priority,
    /** Self-reported by the model. NOT an objective measurement. */
    val confidence: Double,
    @SerialName("action_type") val actionType: ActionType = ActionType.NONE,
    /** filter id, background id, or "exposure=0.3;contrast=0.1" for edits. */
    @SerialName("action_value") val actionValue: String = "",
)

/** The structured result every provider must return (validated before use). */
@Serializable
data class ProviderRecommendation(
    val provider: String,
    val task: String,
    @SerialName("image_quality") val imageQuality: ImageQuality,
    val recommendations: List<Recommendation>,
    val limitations: List<String> = emptyList(),
)

@Serializable
data class ImageInput(val mimeType: String, val base64: String, val width: Int, val height: Int)

/** Lists of ids the model may reference in actions, so recommendations can be applied in the app. */
@Serializable
data class AppContext(
    val filterIds: List<String> = emptyList(),
    val backgroundIds: List<String> = emptyList(),
    val notes: String = "",
)

data class AiRequest(
    val task: AiTask,
    val image: ImageInput?,
    val context: AppContext = AppContext(),
    val userPrompt: String = "",
    val maxOutputTokens: Int = 1500,
    val timeoutMs: Long = 60_000,
)

@Serializable
data class Usage(
    @SerialName("input_tokens") val inputTokens: Long? = null,
    @SerialName("output_tokens") val outputTokens: Long? = null,
    /** Null when pricing for the model is not configured – never guessed. */
    @SerialName("cost_usd") val costUsd: Double? = null,
)

@Serializable
enum class AiErrorKind {
    @SerialName("not_configured") NOT_CONFIGURED,
    @SerialName("invalid_api_key") INVALID_API_KEY,
    @SerialName("rate_limited") RATE_LIMITED,
    @SerialName("timeout") TIMEOUT,
    @SerialName("network") NETWORK,
    @SerialName("provider_error") PROVIDER_ERROR,
    @SerialName("invalid_response") INVALID_RESPONSE,
    @SerialName("consent_missing") CONSENT_MISSING,
    @SerialName("disabled") DISABLED,
}

@Serializable
data class AiError(val kind: AiErrorKind, val message: String, @SerialName("http_status") val httpStatus: Int? = null) {
    val retryable get() = kind == AiErrorKind.TIMEOUT || kind == AiErrorKind.NETWORK || kind == AiErrorKind.RATE_LIMITED
}

/** Outcome of one provider call. */
@Serializable
data class ProviderOutcome(
    val provider: ProviderId,
    val model: String,
    val recommendation: ProviderRecommendation? = null,
    val error: AiError? = null,
    val usage: Usage = Usage(),
    @SerialName("duration_ms") val durationMs: Long = 0,
    @SerialName("validation_warnings") val validationWarnings: List<String> = emptyList(),
) {
    val ok get() = recommendation != null && error == null
}

data class ProviderCapabilities(val text: Boolean = true, val imageInput: Boolean = true, val structuredOutput: Boolean = true, val imageGeneration: Boolean = false)

/** Provider abstraction implemented by the backend (real HTTP) and by mocks in tests. */
interface AiProvider {
    val id: ProviderId
    val model: String
    val capabilities: ProviderCapabilities
    val isConfigured: Boolean
    /** Structured image/text analysis. Never throws: failures are returned as [ProviderOutcome.error]. */
    suspend fun analyze(request: AiRequest): ProviderOutcome
    /** Minimal text round-trip used by "Test connection". */
    suspend fun ping(): ProviderOutcome
}
