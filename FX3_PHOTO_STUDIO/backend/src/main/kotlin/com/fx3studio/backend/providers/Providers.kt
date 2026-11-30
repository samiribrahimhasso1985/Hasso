package com.fx3studio.backend.providers

import com.fx3studio.aicore.AiError
import com.fx3studio.aicore.AiErrorKind
import com.fx3studio.aicore.AiProvider
import com.fx3studio.aicore.AiRequest
import com.fx3studio.aicore.PricingTable
import com.fx3studio.aicore.PromptBuilder
import com.fx3studio.aicore.ProviderCapabilities
import com.fx3studio.aicore.ProviderId
import com.fx3studio.aicore.ProviderOutcome
import com.fx3studio.aicore.RecommendationSchema
import com.fx3studio.aicore.ResponseValidator
import com.fx3studio.aicore.Usage
import com.fx3studio.backend.config.ProviderConfig
import com.fx3studio.backend.security.Redactor
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

/** Result of a generated background image (prompt-only; no customer photograph is ever sent). */
data class GeneratedImage(val bytes: ByteArray, val mimeType: String, val usage: Usage, val model: String)

interface BackgroundImageGenerator {
    val id: ProviderId
    val isConfigured: Boolean
    suspend fun generate(prompt: String, landscape: Boolean): Result<GeneratedImage>
}

class ProviderHttpException(val error: AiError) : Exception(error.message)

/** Shared HTTP plumbing and error mapping. API keys only ever go into request headers. */
abstract class HttpProvider(
    protected val config: ProviderConfig,
    protected val pricing: PricingTable,
    protected val redactor: Redactor,
    protected val timeoutMs: Long,
    protected val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build(),
) : AiProvider {
    override val id: ProviderId get() = config.id
    override val model: String get() = config.model
    override val capabilities = ProviderCapabilities(imageGeneration = config.imageModel != null)
    override val isConfigured: Boolean get() = config.apiKey.isSet && config.enabledByOperator

    protected val json = Json { ignoreUnknownKeys = true }

    protected abstract fun headers(key: String): Map<String, String>

    protected suspend fun post(url: String, body: JsonObject): JsonObject {
        val key = config.apiKey.get() ?: throw ProviderHttpException(AiError(AiErrorKind.NOT_CONFIGURED, "${id.displayName}: API key not configured on the server"))
        val b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(timeoutMs)).header("content-type", "application/json")
        headers(key).forEach { (k, v) -> b.header(k, v) }
        val resp = try {
            http.sendAsync(b.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString()).await()
        } catch (e: HttpTimeoutException) {
            throw ProviderHttpException(AiError(AiErrorKind.TIMEOUT, "${id.displayName}: request timed out after ${timeoutMs / 1000}s"))
        } catch (e: IOException) {
            throw ProviderHttpException(AiError(AiErrorKind.NETWORK, "${id.displayName}: network error (${e.javaClass.simpleName})"))
        } catch (e: java.util.concurrent.CompletionException) {
            val c = e.cause
            if (c is HttpTimeoutException) throw ProviderHttpException(AiError(AiErrorKind.TIMEOUT, "${id.displayName}: request timed out after ${timeoutMs / 1000}s"))
            throw ProviderHttpException(AiError(AiErrorKind.NETWORK, "${id.displayName}: network error (${c?.javaClass?.simpleName ?: "unknown"})"))
        }
        val text = resp.body() ?: ""
        if (resp.statusCode() !in 200..299) throw ProviderHttpException(mapHttpError(resp.statusCode(), text))
        return runCatching { json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw ProviderHttpException(AiError(AiErrorKind.INVALID_RESPONSE, "${id.displayName}: response is not JSON")) }
    }

    protected open fun mapHttpError(status: Int, body: String): AiError {
        val msg = redactor.redact(extractErrorMessage(body)).take(300)
        val kind = when {
            status == 401 || status == 403 -> AiErrorKind.INVALID_API_KEY
            status == 429 -> AiErrorKind.RATE_LIMITED
            status == 408 || status == 504 -> AiErrorKind.TIMEOUT
            else -> AiErrorKind.PROVIDER_ERROR
        }
        return AiError(kind, "${id.displayName}: $msg", status)
    }

    private fun extractErrorMessage(body: String): String = runCatching {
        val o = json.parseToJsonElement(body).jsonObject
        val e = o["error"]
        when (e) {
            is JsonObject -> (e["message"] as? JsonPrimitive)?.content ?: e.toString()
            is JsonPrimitive -> e.content
            else -> body
        }
    }.getOrDefault(body.take(200))

    protected fun finish(rawJsonOrText: JsonElement?, request: AiRequest, usage: Usage, started: Long): ProviderOutcome {
        val withCost = usage.copy(costUsd = pricing.cost(model, usage))
        val duration = System.currentTimeMillis() - started
        if (rawJsonOrText == null) return ProviderOutcome(id, model, error = AiError(AiErrorKind.INVALID_RESPONSE, "${id.displayName}: empty response"), usage = withCost, durationMs = duration)
        val v = if (rawJsonOrText is JsonPrimitive) ResponseValidator.validate(rawJsonOrText.content, id, request.task, request.context.filterIds.toSet(), request.context.backgroundIds.toSet())
        else ResponseValidator.validate(rawJsonOrText, id, request.task, request.context.filterIds.toSet(), request.context.backgroundIds.toSet())
        return if (v.value == null) ProviderOutcome(id, model, error = AiError(AiErrorKind.INVALID_RESPONSE, "${id.displayName}: " + v.errors.joinToString("; ").take(400)), usage = withCost, durationMs = duration)
        else ProviderOutcome(id, model, v.value, null, withCost, duration, v.warnings)
    }

    override suspend fun analyze(request: AiRequest): ProviderOutcome {
        val started = System.currentTimeMillis()
        if (!isConfigured) return ProviderOutcome(id, model, error = AiError(AiErrorKind.NOT_CONFIGURED, "${id.displayName} is not configured on the server"))
        return try { call(request, started) } catch (e: ProviderHttpException) {
            ProviderOutcome(id, model, error = e.error, durationMs = System.currentTimeMillis() - started)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ProviderOutcome(id, model, error = AiError(AiErrorKind.PROVIDER_ERROR, "${id.displayName}: " + redactor.redact(e.message).take(200)), durationMs = System.currentTimeMillis() - started)
        }
    }

    override suspend fun ping(): ProviderOutcome {
        val started = System.currentTimeMillis()
        if (!isConfigured) return ProviderOutcome(id, model, error = AiError(AiErrorKind.NOT_CONFIGURED, "${id.displayName} is not configured on the server"))
        return try {
            val usage = pingCall()
            ProviderOutcome(id, model, usage = usage.copy(costUsd = pricing.cost(model, usage)), durationMs = System.currentTimeMillis() - started)
        } catch (e: ProviderHttpException) {
            ProviderOutcome(id, model, error = e.error, durationMs = System.currentTimeMillis() - started)
        }
    }

    protected abstract suspend fun call(request: AiRequest, started: Long): ProviderOutcome
    protected abstract suspend fun pingCall(): Usage

    protected fun JsonObject.long(vararg path: String): Long? {
        var cur: JsonElement? = this
        for (p in path) cur = (cur as? JsonObject)?.get(p)
        return (cur as? JsonPrimitive)?.longOrNull
    }
}

// ------------------------------------------------------------------------------------------------ Anthropic

/** Anthropic Messages API: image content blocks + forced tool use for structured output. */
class ClaudeProvider(config: ProviderConfig, pricing: PricingTable, redactor: Redactor, timeoutMs: Long) : HttpProvider(config, pricing, redactor, timeoutMs) {
    override fun headers(key: String) = mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")
    private val url get() = "${config.baseUrl}/v1/messages"

    fun buildBody(request: AiRequest): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", request.maxOutputTokens)
        put("system", PromptBuilder.SYSTEM)
        putJsonArray("tools") {
            add(buildJsonObject {
                put("name", "submit_recommendation")
                put("description", "Submit the structured photography recommendation.")
                put("input_schema", RecommendationSchema.schema(RecommendationSchema.Dialect.ANTHROPIC_TOOL))
            })
        }
        putJsonObject("tool_choice") { put("type", "tool"); put("name", "submit_recommendation") }
        putJsonArray("messages") {
            add(buildJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    request.image?.let { img ->
                        add(buildJsonObject {
                            put("type", "image")
                            putJsonObject("source") { put("type", "base64"); put("media_type", img.mimeType); put("data", img.base64) }
                        })
                    }
                    add(buildJsonObject { put("type", "text"); put("text", PromptBuilder.user(request, id)) })
                }
            })
        }
    }

    override suspend fun call(request: AiRequest, started: Long): ProviderOutcome {
        val r = post(url, buildBody(request))
        val usage = Usage(r.long("usage", "input_tokens"), r.long("usage", "output_tokens"))
        val toolInput = (r["content"] as? JsonArray)?.map { it.jsonObject }?.firstOrNull { (it["type"] as? JsonPrimitive)?.content == "tool_use" }?.get("input")
        val text = (r["content"] as? JsonArray)?.map { it.jsonObject }?.firstOrNull { (it["type"] as? JsonPrimitive)?.content == "text" }?.get("text")
        if (toolInput == null && (r["stop_reason"] as? JsonPrimitive)?.content == "max_tokens")
            return ProviderOutcome(id, model, error = AiError(AiErrorKind.INVALID_RESPONSE, "CLAUDE: output truncated (max_tokens)"), usage = usage.copy(costUsd = pricing.cost(model, usage)), durationMs = System.currentTimeMillis() - started)
        return finish(toolInput ?: text, request, usage, started)
    }

    override suspend fun pingCall(): Usage {
        val r = post(url, buildJsonObject {
            put("model", model); put("max_tokens", 16)
            putJsonArray("messages") { add(buildJsonObject { put("role", "user"); put("content", "Reply with the single word OK.") }) }
        })
        return Usage(r.long("usage", "input_tokens"), r.long("usage", "output_tokens"))
    }
}

// ------------------------------------------------------------------------------------------------ OpenAI

/** OpenAI Responses API: input_text + input_image (data URL) with a strict JSON-schema text format. */
class OpenAiProvider(config: ProviderConfig, pricing: PricingTable, redactor: Redactor, timeoutMs: Long) :
    HttpProvider(config, pricing, redactor, timeoutMs), BackgroundImageGenerator {
    override fun headers(key: String) = mapOf("authorization" to "Bearer $key")

    fun buildBody(request: AiRequest): JsonObject = buildJsonObject {
        put("model", model)
        put("instructions", PromptBuilder.SYSTEM)
        put("max_output_tokens", request.maxOutputTokens)
        putJsonArray("input") {
            add(buildJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    add(buildJsonObject { put("type", "input_text"); put("text", PromptBuilder.user(request, id)) })
                    request.image?.let { img -> add(buildJsonObject { put("type", "input_image"); put("image_url", "data:${img.mimeType};base64,${img.base64}"); put("detail", "high") }) }
                }
            })
        }
        putJsonObject("text") {
            putJsonObject("format") {
                put("type", "json_schema"); put("name", "photo_recommendation"); put("strict", true)
                put("schema", RecommendationSchema.schema(RecommendationSchema.Dialect.JSON_SCHEMA_STRICT))
            }
        }
    }

    override suspend fun call(request: AiRequest, started: Long): ProviderOutcome {
        val r = post("${config.baseUrl}/v1/responses", buildBody(request))
        val usage = Usage(r.long("usage", "input_tokens"), r.long("usage", "output_tokens"))
        val contents = (r["output"] as? JsonArray).orEmpty().map { it.jsonObject }
            .filter { (it["type"] as? JsonPrimitive)?.content == "message" }
            .flatMap { (it["content"] as? JsonArray).orEmpty().map { c -> c.jsonObject } }
        contents.firstOrNull { (it["type"] as? JsonPrimitive)?.content == "refusal" }?.let {
            return ProviderOutcome(id, model, error = AiError(AiErrorKind.PROVIDER_ERROR, "CHATGPT refused: " + ((it["refusal"] as? JsonPrimitive)?.content ?: "")), usage = usage, durationMs = System.currentTimeMillis() - started)
        }
        val text = contents.filter { (it["type"] as? JsonPrimitive)?.content == "output_text" }.joinToString("") { (it["text"] as? JsonPrimitive)?.content ?: "" }
        if (text.isBlank() && (r["status"] as? JsonPrimitive)?.content == "incomplete")
            return ProviderOutcome(id, model, error = AiError(AiErrorKind.INVALID_RESPONSE, "CHATGPT: response incomplete"), usage = usage, durationMs = System.currentTimeMillis() - started)
        return finish(if (text.isBlank()) null else JsonPrimitive(text), request, usage, started)
    }

    override suspend fun pingCall(): Usage {
        val r = post("${config.baseUrl}/v1/responses", buildJsonObject { put("model", model); put("input", "Reply with the single word OK."); put("max_output_tokens", 16) })
        return Usage(r.long("usage", "input_tokens"), r.long("usage", "output_tokens"))
    }

    override suspend fun generate(prompt: String, landscape: Boolean): Result<GeneratedImage> = runCatching {
        val imageModel = config.imageModel ?: error("No image model configured")
        val r = post("${config.baseUrl}/v1/images/generations", buildJsonObject {
            put("model", imageModel); put("prompt", prompt); put("n", 1); put("size", if (landscape) "1536x1024" else "1024x1536")
        })
        val b64 = (r["data"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("b64_json")?.jsonPrimitive?.content
            ?: throw ProviderHttpException(AiError(AiErrorKind.INVALID_RESPONSE, "CHATGPT: no image returned"))
        val usage = Usage(r.long("usage", "input_tokens"), r.long("usage", "output_tokens"))
        GeneratedImage(java.util.Base64.getDecoder().decode(b64), "image/png", usage.copy(costUsd = pricing.cost(imageModel, usage)), imageModel)
    }
}

// ------------------------------------------------------------------------------------------------ Gemini

/** Gemini API generateContent: inlineData image part + text part, JSON response schema. */
class GeminiProvider(config: ProviderConfig, pricing: PricingTable, redactor: Redactor, timeoutMs: Long) :
    HttpProvider(config, pricing, redactor, timeoutMs), BackgroundImageGenerator {
    override fun headers(key: String) = mapOf("x-goog-api-key" to key)
    private fun url(m: String) = "${config.baseUrl}/v1beta/models/$m:generateContent"

    override fun mapHttpError(status: Int, body: String): AiError {
        val base = super.mapHttpError(status, body)
        // Gemini reports invalid keys as HTTP 400 with reason API_KEY_INVALID.
        return if (status == 400 && (body.contains("API_KEY_INVALID") || body.contains("API key not valid"))) base.copy(kind = AiErrorKind.INVALID_API_KEY) else base
    }

    fun buildBody(request: AiRequest): JsonObject = buildJsonObject {
        putJsonObject("systemInstruction") { putJsonArray("parts") { add(buildJsonObject { put("text", PromptBuilder.SYSTEM) }) } }
        putJsonArray("contents") {
            add(buildJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    request.image?.let { img -> add(buildJsonObject { putJsonObject("inlineData") { put("mimeType", img.mimeType); put("data", img.base64) } }) }
                    add(buildJsonObject { put("text", PromptBuilder.user(request, id)) })
                }
            })
        }
        putJsonObject("generationConfig") {
            put("responseMimeType", "application/json")
            put("responseSchema", RecommendationSchema.schema(RecommendationSchema.Dialect.OPENAPI_GEMINI))
            put("maxOutputTokens", request.maxOutputTokens)
        }
    }

    private fun usageOf(r: JsonObject) = Usage(r.long("usageMetadata", "promptTokenCount"), r.long("usageMetadata", "candidatesTokenCount"))

    override suspend fun call(request: AiRequest, started: Long): ProviderOutcome {
        val r = post(url(model), buildBody(request))
        val usage = usageOf(r)
        (r["promptFeedback"] as? JsonObject)?.get("blockReason")?.let {
            return ProviderOutcome(id, model, error = AiError(AiErrorKind.PROVIDER_ERROR, "GEMINI blocked the request: ${it.jsonPrimitive.content}"), usage = usage, durationMs = System.currentTimeMillis() - started)
        }
        val cand = (r["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject
        val text = (cand?.get("content") as? JsonObject)?.get("parts")?.jsonArray?.joinToString("") { (it.jsonObject["text"] as? JsonPrimitive)?.content ?: "" }
        val finish = (cand?.get("finishReason") as? JsonPrimitive)?.content
        if (text.isNullOrBlank()) return ProviderOutcome(id, model, error = AiError(AiErrorKind.INVALID_RESPONSE, "GEMINI: no text (finishReason=$finish)"), usage = usage.copy(costUsd = pricing.cost(model, usage)), durationMs = System.currentTimeMillis() - started)
        return finish(JsonPrimitive(text), request, usage, started)
    }

    override suspend fun pingCall(): Usage {
        val r = post(url(model), buildJsonObject {
            putJsonArray("contents") { add(buildJsonObject { put("role", "user"); putJsonArray("parts") { add(buildJsonObject { put("text", "Reply with the single word OK.") }) } }) }
            putJsonObject("generationConfig") { put("maxOutputTokens", 16) }
        })
        return usageOf(r)
    }

    override suspend fun generate(prompt: String, landscape: Boolean): Result<GeneratedImage> = runCatching {
        val imageModel = config.imageModel ?: error("No image model configured")
        val r = post(url(imageModel), buildJsonObject {
            putJsonArray("contents") { add(buildJsonObject { put("role", "user"); putJsonArray("parts") { add(buildJsonObject { put("text", prompt + if (landscape) " Landscape 3:2 format." else " Portrait 2:3 format.") }) } }) }
            putJsonObject("generationConfig") { put("responseModalities", buildJsonArray { add(JsonPrimitive("IMAGE")); add(JsonPrimitive("TEXT")) }) }
        })
        val part = (r["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?.map { it.jsonObject }?.firstOrNull { it["inlineData"] != null }?.get("inlineData")?.jsonObject
            ?: throw ProviderHttpException(AiError(AiErrorKind.INVALID_RESPONSE, "GEMINI: no image returned"))
        val usage = usageOf(r)
        GeneratedImage(java.util.Base64.getDecoder().decode(part["data"]!!.jsonPrimitive.content), part["mimeType"]?.jsonPrimitive?.content ?: "image/png",
            usage.copy(costUsd = pricing.cost(imageModel, usage)), imageModel)
    }
}

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
