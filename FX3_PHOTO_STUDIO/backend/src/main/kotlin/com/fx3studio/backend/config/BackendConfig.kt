package com.fx3studio.backend.config

import com.fx3studio.aicore.ModelPricing
import com.fx3studio.aicore.PricingTable
import com.fx3studio.aicore.ProviderId
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Reads a secret from an environment variable or from a file named by `<NAME>_FILE` (Docker / Kubernetes secrets).
 * File-based secrets are re-read when the file changes, so keys can be rotated without restarting the server.
 */
class SecretSource(private val name: String, private val env: (String) -> String? = System::getenv) {
    @Volatile private var cached: String? = null
    @Volatile private var mtime = -1L

    fun get(): String? {
        env("${name}_FILE")?.takeIf { it.isNotBlank() }?.let { path ->
            val f = File(path)
            if (!f.exists()) return null
            val m = f.lastModified()
            if (m != mtime) { cached = f.readText().trim().ifBlank { null }; mtime = m }
            return cached
        }
        return env(name)?.trim()?.ifBlank { null }
    }

    val isSet: Boolean get() = get() != null
}

data class ProviderConfig(
    val id: ProviderId,
    val apiKey: SecretSource,
    val model: String,
    val baseUrl: String,
    val imageModel: String?,
    val enabledByOperator: Boolean,
)

data class BackendConfig(
    val port: Int,
    val providers: Map<ProviderId, ProviderConfig>,
    /** SHA-256 hex hashes of the client tokens allowed to call this backend. */
    val clientTokenHashes: SecretSource,
    val pricing: PricingTable,
    val usageFile: File,
    val providerTimeoutMs: Long,
    val maxImageBytes: Int,
    val maxBodyBytes: Int,
    /** Requests per minute per app token (0 = unlimited). */
    val rateLimitPerMinute: Int = 60,
) {
    companion object {
        /**
         * Model defaults are only defaults – set FX3_*_MODEL to a model your account can use.
         * Provider API keys are NEVER read from anything but the server environment / secret files.
         */
        fun fromEnv(env: (String) -> String? = System::getenv): BackendConfig {
            fun v(n: String, d: String) = env(n)?.takeIf { it.isNotBlank() } ?: d
            fun provider(id: ProviderId, prefix: String, model: String, base: String, image: String?) = ProviderConfig(
                id, SecretSource("FX3_${prefix}_API_KEY", env), v("FX3_${prefix}_MODEL", model), v("FX3_${prefix}_BASE_URL", base).trimEnd('/'),
                image?.let { v("FX3_${prefix}_IMAGE_MODEL", it) }, v("FX3_${prefix}_ENABLED", "true").toBoolean(),
            )
            val pricingFile = env("FX3_PRICING_FILE")?.let(::File)
            val pricing = if (pricingFile?.exists() == true)
                PricingTable(Json { ignoreUnknownKeys = true }.decodeFromString<Map<String, ModelPricing>>(pricingFile.readText()))
            else PricingTable.EMPTY
            return BackendConfig(
                port = v("FX3_PORT", "8080").toInt(),
                providers = mapOf(
                    ProviderId.CLAUDE to provider(ProviderId.CLAUDE, "CLAUDE", "claude-opus-5-5", "https://api.anthropic.com", null),
                    ProviderId.OPENAI to provider(ProviderId.OPENAI, "OPENAI", "gpt-5", "https://api.openai.com", "gpt-image-1"),
                    ProviderId.GEMINI to provider(ProviderId.GEMINI, "GEMINI", "gemini-2.5-flash", "https://generativelanguage.googleapis.com", "gemini-2.5-flash-image"),
                ),
                clientTokenHashes = SecretSource("FX3_CLIENT_TOKEN_SHA256", env),
                pricing = pricing,
                usageFile = File(v("FX3_USAGE_FILE", "data/usage.jsonl")),
                providerTimeoutMs = v("FX3_PROVIDER_TIMEOUT_MS", "90000").toLong(),
                maxImageBytes = v("FX3_MAX_IMAGE_BYTES", (8 * 1024 * 1024).toString()).toInt(),
                maxBodyBytes = v("FX3_MAX_BODY_BYTES", (12 * 1024 * 1024).toString()).toInt(),
                rateLimitPerMinute = v("FX3_RATE_LIMIT_PER_MINUTE", "60").toInt(),
            )
        }
    }
}
