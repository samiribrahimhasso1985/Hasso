package com.fx3studio.aicore.api

import com.fx3studio.aicore.AiError
import com.fx3studio.aicore.AiTask
import com.fx3studio.aicore.AppContext
import com.fx3studio.aicore.ProviderId
import com.fx3studio.aicore.ProviderSelection
import com.fx3studio.aicore.Usage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/* Wire contract between the FX3 app and the FX3 AI backend (shared by both). */

@Serializable
data class ApiImage(@SerialName("mime_type") val mimeType: String, val base64: String, val width: Int, val height: Int)

@Serializable
data class AnalyzeRequest(
    val task: AiTask,
    /** Explicit provider list (manual / collaboration) – or empty with selection = auto. */
    val providers: List<ProviderId> = emptyList(),
    val selection: ProviderSelection? = null,
    /** Providers the photographer explicitly consented to send THIS image to. */
    @SerialName("consented_providers") val consentedProviders: List<ProviderId> = emptyList(),
    val image: ApiImage? = null,
    val context: AppContext = AppContext(),
    val prompt: String = "",
    @SerialName("max_output_tokens") val maxOutputTokens: Int = 1500,
    /** Providers the user has disabled in the app ("disconnect"). */
    @SerialName("enabled_providers") val enabledProviders: List<ProviderId> = ProviderId.entries,
)

@Serializable
data class EstimateRequest(val task: AiTask, val selection: ProviderSelection, val width: Int? = null, val height: Int? = null,
    @SerialName("has_image") val hasImage: Boolean = true, @SerialName("enabled_providers") val enabledProviders: List<ProviderId> = ProviderId.entries)

@Serializable
data class EstimateResponse(val providers: List<ProviderId>, @SerialName("per_provider_usd") val perProviderUsd: Map<String, Double?>, @SerialName("total_usd") val totalUsd: Double?, val note: String)

@Serializable
data class ProviderInfo(
    val id: ProviderId, val name: String, val vendor: String, val configured: Boolean, @SerialName("enabled_by_operator") val enabledByOperator: Boolean,
    val model: String, @SerialName("image_model") val imageModel: String?, @SerialName("pricing_configured") val pricingConfigured: Boolean,
)

@Serializable
data class TestResult(val provider: ProviderId, val ok: Boolean, val model: String, @SerialName("duration_ms") val durationMs: Long, val usage: Usage, val error: AiError? = null)

@Serializable
data class GenerateBackgroundRequest(val provider: ProviderId, val prompt: String, val landscape: Boolean = false)

@Serializable
data class GenerateBackgroundResponse(val provider: ProviderId, val model: String, @SerialName("mime_type") val mimeType: String, @SerialName("image_base64") val imageBase64: String, val usage: Usage)

@Serializable
data class ErrorBody(val error: String, val kind: String? = null)

