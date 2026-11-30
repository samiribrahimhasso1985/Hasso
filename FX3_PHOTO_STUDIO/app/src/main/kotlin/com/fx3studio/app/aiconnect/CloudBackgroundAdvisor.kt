package com.fx3studio.app.aiconnect

import com.fx3studio.aicore.ActionType
import com.fx3studio.aicore.AiTask
import com.fx3studio.aicore.AppContext
import com.fx3studio.aicore.ProviderId
import com.fx3studio.app.AppContainer
import com.fx3studio.feature.background.domain.AiBackgroundSuggestion
import com.fx3studio.feature.background.domain.BackgroundAiAdvisor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Connects the Smart Background Director to Claude / ChatGPT / Gemini through the secure backend. */
class CloudBackgroundAdvisor(private val c: AppContainer) : BackgroundAiAdvisor {
    override val available: Boolean get() = c.aiCloud.isConfigured && !c.aiCloud.isLocalOnly
    override val analysisProviders: List<Pair<String, String>>
        get() = c.aiCloud.enabledProviders().sortedBy { it.ordinal }.map { it.wireName to it.displayName }
    override val generationProviders: List<Pair<String, String>>
        get() = c.aiCloud.enabledProviders().filter { it != ProviderId.CLAUDE }.sortedBy { it.ordinal }.map { it.wireName to it.displayName }

    override suspend fun recommend(photoPath: String, backgroundIds: List<String>, consentedProviders: Set<String>): Result<List<AiBackgroundSuggestion>> = runCatching {
        val consented = consentedProviders.mapNotNull(ProviderId::fromWire).toSet()
        require(consented.isNotEmpty()) { "No provider selected" }
        val image = withContext(Dispatchers.Default) { ImageUploadPreparer.fromPath(photoPath, c.settings.value.aiUploadMaxEdge) } ?: error("Cannot read photo")
        val builtIn = backgroundIds.filter { !it.startsWith("file:") }
        val result = c.aiCloud.analyze(AiTask.BACKGROUND, consented.toList(), null, consented, image, AppContext(backgroundIds = builtIn))
        val failures = result.outcomes.filter { !it.ok }
        val suggestions = result.outcomes.mapNotNull { it.recommendation }.flatMap { rec ->
            rec.recommendations.filter { it.actionType == ActionType.BACKGROUND && it.actionValue in builtIn }
                .map { AiBackgroundSuggestion(it.actionValue, rec.provider, it.description.take(240), it.priority.name.lowercase()) }
        }
        if (suggestions.isEmpty() && failures.isNotEmpty()) error(failures.joinToString("; ") { it.error?.message ?: it.provider.displayName })
        suggestions
    }

    override suspend fun generate(provider: String, prompt: String, landscape: Boolean): Result<ByteArray> = runCatching {
        val id = ProviderId.fromWire(provider) ?: error("Unknown provider")
        val r = c.aiCloud.generateBackground(id, prompt, landscape)
        android.util.Base64.decode(r.imageBase64, android.util.Base64.DEFAULT)
    }
}
