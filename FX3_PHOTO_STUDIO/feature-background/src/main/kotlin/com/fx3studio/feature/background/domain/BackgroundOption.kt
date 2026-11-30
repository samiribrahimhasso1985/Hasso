package com.fx3studio.feature.background.domain

import com.fx3studio.domain.background.BackgroundCategory
import java.util.Locale

enum class BackgroundSource { BUILT_IN, IMPORTED, AI_GENERATED }

/**
 * A selectable background. Built-ins are rendered procedurally at the photo's resolution; imported and AI-generated
 * backgrounds are image files stored locally ([filePath]).
 */
data class BackgroundOption(
    val id: String,
    val names: Map<String, String>,
    val category: BackgroundCategory,
    val source: BackgroundSource = BackgroundSource.BUILT_IN,
    val filePath: String? = null,
) {
    fun name(locale: Locale = Locale.getDefault()): String = names[locale.language] ?: names["en"] ?: id
}

/** A background suggested by an AI provider for the current photo (with the provider's own reasoning). */
data class AiBackgroundSuggestion(val backgroundId: String, val provider: String, val reason: String, val priority: String)

/** Bridge to the app's secure cloud AI service (implemented in :app). */
interface BackgroundAiAdvisor {
    /** False when no backend is configured or local-only mode is on. */
    val available: Boolean
    /** Providers that can analyse the photo: id -> display name. */
    val analysisProviders: List<Pair<String, String>>
    /** Providers that can generate background plates. */
    val generationProviders: List<Pair<String, String>>
    /** Uploads (a resized copy of) the photo ONLY to [consentedProviders]. */
    suspend fun recommend(photoPath: String, backgroundIds: List<String>, consentedProviders: Set<String>): Result<List<AiBackgroundSuggestion>>
    /** Prompt-only generation; no photograph is uploaded. Returns encoded image bytes. */
    suspend fun generate(provider: String, prompt: String, landscape: Boolean): Result<ByteArray>
}
