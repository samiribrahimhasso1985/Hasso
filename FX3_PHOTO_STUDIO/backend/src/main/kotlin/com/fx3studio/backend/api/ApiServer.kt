package com.fx3studio.backend.api

import com.fx3studio.aicore.AiError
import com.fx3studio.aicore.api.*
import com.fx3studio.aicore.AiErrorKind
import com.fx3studio.aicore.AiProvider
import com.fx3studio.aicore.AiRequest
import com.fx3studio.aicore.AiRoutingEngine
import com.fx3studio.aicore.AiTask
import com.fx3studio.aicore.AppContext
import com.fx3studio.aicore.ImageInput
import com.fx3studio.aicore.MultiAiOrchestrator
import com.fx3studio.aicore.OperatingMode
import com.fx3studio.aicore.PromptBuilder
import com.fx3studio.aicore.ProviderId
import com.fx3studio.aicore.ProviderOutcome
import com.fx3studio.aicore.ProviderSelection
import com.fx3studio.aicore.RoutingDecision
import com.fx3studio.aicore.Usage
import com.fx3studio.backend.config.BackendConfig
import com.fx3studio.backend.providers.BackgroundImageGenerator
import com.fx3studio.backend.providers.ClaudeProvider
import com.fx3studio.backend.providers.GeminiProvider
import com.fx3studio.backend.providers.OpenAiProvider
import com.fx3studio.backend.security.ClientAuth
import com.fx3studio.backend.security.Log
import com.fx3studio.backend.security.Redactor
import com.fx3studio.backend.usage.UsageRecord
import com.fx3studio.backend.usage.UsageStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.time.YearMonth
import java.util.Base64
import java.util.concurrent.Executors

/**
 * HTTPS-fronted REST API used by the Android app. Terminate TLS in front of it (see docker-compose / Caddyfile);
 * the server binds to localhost by default inside the container network.
 */
class ApiServer(
    private val config: BackendConfig,
    private val providers: Map<ProviderId, AiProvider>,
    private val generators: Map<ProviderId, BackgroundImageGenerator>,
    private val usage: UsageStore = UsageStore(config.usageFile),
) {
    private val redactor = Redactor(config)
    private val auth = ClientAuth(config)
    private val limiter = com.fx3studio.backend.security.RateLimiter(config.rateLimitPerMinute)
    private val router = AiRoutingEngine(config.pricing)
    private val orchestrator = MultiAiOrchestrator(providers, router)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true }
    private var server: HttpServer? = null

    val port: Int get() = server?.address?.port ?: config.port

    fun start(bind: String = "0.0.0.0"): ApiServer {
        val s = HttpServer.create(InetSocketAddress(bind, config.port), 64)
        s.executor = Executors.newFixedThreadPool(16)
        s.createContext("/") { ex -> runCatching { handle(ex) }.onFailure { e -> Log.info(redactor, "handler error: ${e.javaClass.simpleName} ${e.message}"); runCatching { send(ex, 500, ErrorBody("internal error")) } }; ex.close() }
        s.start(); server = s
        Log.info(redactor, "listening on $bind:${s.address.port}; providers configured: " + providers.values.filter { it.isConfigured }.joinToString { it.id.displayName })
        return this
    }

    fun stop() { server?.stop(0) }

    private inline fun <reified T> send(ex: HttpExchange, status: Int, body: T) {
        val bytes = json.encodeToString(body).toByteArray()
        ex.responseHeaders.add("content-type", "application/json; charset=utf-8")
        ex.responseHeaders.add("cache-control", "no-store")
        ex.responseHeaders.add("x-content-type-options", "nosniff")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun body(ex: HttpExchange): String? {
        val bytes = ex.requestBody.readNBytes(config.maxBodyBytes + 1)
        return if (bytes.size > config.maxBodyBytes) null else bytes.decodeToString()
    }

    private fun handle(ex: HttpExchange) {
        val path = ex.requestURI.path.trimEnd('/')
        val method = ex.requestMethod
        if (path == "/v1/health" && method == "GET") { send(ex, 200, mapOf("status" to "ok")); return }
        val authHeader = ex.requestHeaders.getFirst("authorization")
        if (!auth.allowed(authHeader)) { send(ex, 401, ErrorBody("unauthorized")); return }
        if (!limiter.tryAcquire(com.fx3studio.backend.security.Hashing.sha256Hex(authHeader!!))) { send(ex, 429, ErrorBody("rate limit exceeded", "rate_limited")); return }
        when {
            path == "/v1/providers" && method == "GET" -> send(ex, 200, providers.values.map { p ->
                val c = config.providers[p.id]!!
                ProviderInfo(p.id, p.id.displayName, p.id.vendor, p.isConfigured, c.enabledByOperator, p.model, c.imageModel, config.pricing.priceFor(p.model) != null)
            })
            path.startsWith("/v1/providers/") && path.endsWith("/test") && method == "POST" -> {
                val id = ProviderId.fromWire(path.removePrefix("/v1/providers/").removeSuffix("/test")) ?: run { send(ex, 404, ErrorBody("unknown provider")); return }
                val out = runBlocking { providers.getValue(id).ping() }
                record(out, "test")
                send(ex, 200, TestResult(id, out.error == null, out.model, out.durationMs, out.usage, out.error))
            }
            path == "/v1/estimate" && method == "POST" -> {
                val r = parse<EstimateRequest>(ex) ?: return
                val statuses = orchestrator.statuses(r.enabledProviders.toSet())
                val d = router.route(r.selection, r.task, statuses, ProviderId.entries.toSet(), r.hasImage, r.width, r.height)
                if (d is RoutingDecision.Blocked) { send(ex, 409, ErrorBody(d.reason, "blocked")); return }
                d as RoutingDecision.Run
                val per = d.providers.associate { it.wireName to config.pricing.estimate(it, providers.getValue(it).model, r.width, r.height, 2500, 1500) }
                send(ex, 200, EstimateResponse(d.providers, per, d.estimatedCostUsd,
                    if (d.costKnownForAll) "Estimate from configured prices; actual usage may differ." else "Cost unknown: pricing not configured for at least one model."))
            }
            path == "/v1/analyze" && method == "POST" -> analyze(ex)
            path == "/v1/backgrounds/generate" && method == "POST" -> generateBackground(ex)
            path == "/v1/usage" && method == "GET" -> {
                val month = ex.requestURI.query?.split('&')?.firstOrNull { it.startsWith("month=") }?.substringAfter('=')?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
                send(ex, 200, usage.summary(month))
            }
            else -> send(ex, 404, ErrorBody("not found"))
        }
    }

    private inline fun <reified T> parse(ex: HttpExchange): T? {
        val text = body(ex) ?: run { send(ex, 413, ErrorBody("request too large")); return null }
        return runCatching { json.decodeFromString<T>(text) }.getOrElse { send(ex, 400, ErrorBody("invalid request: ${it.message?.lineSequence()?.firstOrNull()?.take(120)}")); null }
    }

    private fun analyze(ex: HttpExchange) {
        val r = parse<AnalyzeRequest>(ex) ?: return
        val image = r.image?.let { img ->
            if (img.mimeType !in setOf("image/jpeg", "image/png", "image/webp")) { send(ex, 400, ErrorBody("unsupported image type")); return }
            val size = runCatching { Base64.getDecoder().decode(img.base64).size }.getOrElse { send(ex, 400, ErrorBody("image is not valid base64")); return }
            if (size > config.maxImageBytes) { send(ex, 413, ErrorBody("image too large; resize before upload")); return }
            ImageInput(img.mimeType, img.base64, img.width, img.height)
        }
        val consented = r.consentedProviders.toSet()
        val enabled = r.enabledProviders.toSet()
        val request = AiRequest(r.task, image, r.context, r.prompt, r.maxOutputTokens.coerceIn(256, 4000), config.providerTimeoutMs)
        val (ids, mode) = if (r.providers.isNotEmpty()) r.providers to (if (r.providers.size == 1) OperatingMode.MANUAL else OperatingMode.COLLABORATION) else {
            val d = router.route(r.selection ?: ProviderSelection.AUTOMATIC, r.task, orchestrator.statuses(enabled), consented, image != null, image?.width, image?.height,
                PromptBuilder.user(request, ProviderId.CLAUDE).length, request.maxOutputTokens)
            when (d) {
                is RoutingDecision.Blocked -> { send(ex, 409, ErrorBody(d.reason + if (d.needsConsentFor.isNotEmpty()) " (" + d.needsConsentFor.joinToString { it.displayName } + ")" else "", "blocked")); return }
                is RoutingDecision.Run -> d.providers to d.mode
            }
        }
        // Server-side consent enforcement: images are never forwarded to a provider without explicit consent.
        val result = runBlocking { orchestrator.run(request, ids, consented, mode, enabled) }
        result.outcomes.forEach { record(it, r.task.wire) }
        send(ex, 200, result)
    }

    private fun generateBackground(ex: HttpExchange) {
        val r = parse<GenerateBackgroundRequest>(ex) ?: return
        val gen = generators[r.provider]
        if (gen == null || !gen.isConfigured) { send(ex, 409, ErrorBody("${r.provider.displayName} image generation is not configured", "not_configured")); return }
        val prompt = "Photographic studio background plate for portrait compositing, no people, no text, no logos, soft depth of field. " + r.prompt.take(600)
        val started = System.currentTimeMillis()
        val out = runBlocking { gen.generate(prompt, r.landscape) }
        out.onSuccess { g ->
            usage.append(UsageRecord(System.currentTimeMillis(), r.provider.wireName, g.model, "generate_background", g.usage.inputTokens, g.usage.outputTokens, g.usage.costUsd, System.currentTimeMillis() - started, true))
            send(ex, 200, GenerateBackgroundResponse(r.provider, g.model, g.mimeType, Base64.getEncoder().encodeToString(g.bytes), g.usage))
        }.onFailure { e ->
            val err = (e as? com.fx3studio.backend.providers.ProviderHttpException)?.error ?: AiError(AiErrorKind.PROVIDER_ERROR, redactor.redact(e.message))
            usage.append(UsageRecord(System.currentTimeMillis(), r.provider.wireName, config.providers[r.provider]?.imageModel ?: "", "generate_background", durationMs = System.currentTimeMillis() - started, ok = false, error = err.kind.name))
            send(ex, 502, ErrorBody(redactor.redact(err.message), err.kind.name.lowercase()))
        }
    }

    private fun record(o: ProviderOutcome, op: String) {
        if (o.error?.kind == AiErrorKind.CONSENT_MISSING || o.error?.kind == AiErrorKind.NOT_CONFIGURED || o.error?.kind == AiErrorKind.DISABLED) return // nothing was sent
        usage.append(UsageRecord(System.currentTimeMillis(), o.provider.wireName, o.model, op, o.usage.inputTokens, o.usage.outputTokens, o.usage.costUsd, o.durationMs, o.error == null, o.error?.kind?.name))
        Log.info(redactor, "${o.provider.displayName} $op ok=${o.error == null} in=${o.usage.inputTokens} out=${o.usage.outputTokens} ${o.durationMs}ms ${o.error?.message ?: ""}")
    }

    companion object {
        fun create(config: BackendConfig): ApiServer {
            val redactor = Redactor(config)
            val claude = ClaudeProvider(config.providers.getValue(ProviderId.CLAUDE), config.pricing, redactor, config.providerTimeoutMs)
            val openai = OpenAiProvider(config.providers.getValue(ProviderId.OPENAI), config.pricing, redactor, config.providerTimeoutMs)
            val gemini = GeminiProvider(config.providers.getValue(ProviderId.GEMINI), config.pricing, redactor, config.providerTimeoutMs)
            return ApiServer(config, mapOf(ProviderId.CLAUDE to claude, ProviderId.OPENAI to openai, ProviderId.GEMINI to gemini),
                mapOf(ProviderId.OPENAI to openai, ProviderId.GEMINI to gemini))
        }
    }
}
