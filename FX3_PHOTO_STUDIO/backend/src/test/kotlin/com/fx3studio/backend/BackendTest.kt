package com.fx3studio.backend

import com.fx3studio.aicore.AiErrorKind
import com.fx3studio.aicore.AiRequest
import com.fx3studio.aicore.AiTask
import com.fx3studio.aicore.AppContext
import com.fx3studio.aicore.ImageInput
import com.fx3studio.aicore.ModelPricing
import com.fx3studio.aicore.PricingTable
import com.fx3studio.aicore.ProviderId
import com.fx3studio.backend.api.ApiServer
import com.fx3studio.backend.config.BackendConfig
import com.fx3studio.backend.config.SecretSource
import com.fx3studio.backend.providers.ClaudeProvider
import com.fx3studio.backend.providers.GeminiProvider
import com.fx3studio.backend.providers.OpenAiProvider
import com.fx3studio.backend.security.Hashing
import com.fx3studio.backend.security.Log
import com.fx3studio.backend.security.Redactor
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tests against a LOCAL STUB that reproduces each provider's documented wire format. They verify our request
 * construction and response parsing, not the live services. Live tests run only with FX3_LIVE_TESTS=1 and real keys.
 */
class BackendTest {
    private val CLAUDE_KEY = "sk-ant-test-0123456789abcdefghij"
    private val OPENAI_KEY = "sk-test-openai-0123456789abcdef"
    private val GEMINI_KEY = "AIzaTestGemini0123456789abcdefgh"
    private val CLIENT_TOKEN = "client-token-abcdefghijklmnopqrstuvwxyz"

    private lateinit var stub: HttpServer
    private val received = CopyOnWriteArrayList<Pair<String, String>>() // path, body
    private val receivedHeaders = CopyOnWriteArrayList<Map<String, String>>()
    @Volatile private var mode = "ok"
    private lateinit var tmp: File
    private val logLines = CopyOnWriteArrayList<String>()

    private fun recJson(provider: String, score: Int = 78) = """{"provider":"$provider","task":"lighting","image_quality":{"score":$score,"sharpness":"eyes sharp","exposure":"slightly dark"},
        "recommendations":[{"category":"lighting","title":"Raise key light","description":"Raise the key light for catchlights in both eyes","priority":"high","confidence":0.8,"action_type":"none","action_value":""},
        {"category":"exposure","title":"Brighten","description":"Increase exposure slightly","priority":"medium","confidence":0.6,"action_type":"edit","action_value":"exposure=0.3"}],"limitations":["single frame"]}"""

    @Before fun startStub() {
        tmp = Files.createTempDirectory("fx3backend").toFile()
        Log.sink = { logLines += it }
        stub = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        stub.createContext("/") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            received += ex.requestURI.path to body
            receivedHeaders += ex.requestHeaders.mapValues { it.value.first() }.mapKeys { it.key.lowercase() }
            val path = ex.requestURI.path
            val (status, resp) = when {
                mode == "timeout" -> { Thread.sleep(3000); 200 to "{}" }
                mode == "badkey" && path.contains("generateContent") -> 400 to """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key. key=$GEMINI_KEY","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}"""
                mode == "badkey" -> 401 to """{"error":{"type":"authentication_error","message":"invalid x-api-key $CLAUDE_KEY $OPENAI_KEY"}}"""
                mode == "garbage" && path == "/v1/messages" -> 200 to """{"content":[{"type":"text","text":"I think the photo is nice"}],"usage":{"input_tokens":10,"output_tokens":5},"stop_reason":"end_turn"}"""
                path == "/v1/messages" -> 200 to """{"id":"msg_1","type":"message","role":"assistant","content":[{"type":"tool_use","id":"tu_1","name":"submit_recommendation","input":${recJson("claude")}}],"stop_reason":"tool_use","usage":{"input_tokens":1800,"output_tokens":420}}"""
                path == "/v1/responses" -> 200 to Json.encodeToString(JsonObject.serializer(), Json.parseToJsonElement(
                    """{"id":"resp_1","object":"response","status":"completed","output":[{"type":"reasoning","id":"rs_1","summary":[]},{"type":"message","id":"m1","role":"assistant","content":[{"type":"output_text","text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), recJson("openai", 74))}}]}],"usage":{"input_tokens":1500,"output_tokens":380,"total_tokens":1880}}""").jsonObject)
                path == "/v1/images/generations" -> 200 to """{"created":1,"data":[{"b64_json":"iVBORw0KGgo="}],"usage":{"input_tokens":20,"output_tokens":4000}}"""
                path.endsWith("gemini-test:generateContent") -> 200 to Json.encodeToString(JsonObject.serializer(), Json.parseToJsonElement(
                    """{"candidates":[{"content":{"role":"model","parts":[{"text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), recJson("gemini", 50))}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":1290,"candidatesTokenCount":350,"totalTokenCount":1640}}""").jsonObject)
                path.endsWith("gemini-img:generateContent") -> 200 to """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"iVBORw0KGgo="}}]}}],"usageMetadata":{"promptTokenCount":30,"candidatesTokenCount":1290}}"""
                else -> 404 to "{}"
            }
            val bytes = resp.toByteArray()
            runCatching { ex.sendResponseHeaders(status, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) } }
            ex.close()
        }
        stub.start()
    }

    @After fun stopStub() { stub.stop(0); tmp.deleteRecursively(); Log.sink = { System.err.println(it) } }

    private fun env(extra: Map<String, String> = emptyMap(), keys: Boolean = true): (String) -> String? {
        val base = "http://127.0.0.1:${stub.address.port}"
        val m = mutableMapOf(
            "FX3_PORT" to "0", "FX3_CLAUDE_BASE_URL" to base, "FX3_OPENAI_BASE_URL" to base, "FX3_GEMINI_BASE_URL" to base,
            "FX3_CLAUDE_MODEL" to "claude-test", "FX3_OPENAI_MODEL" to "gpt-test", "FX3_GEMINI_MODEL" to "gemini-test", "FX3_GEMINI_IMAGE_MODEL" to "gemini-img",
            "FX3_CLIENT_TOKEN_SHA256" to Hashing.sha256Hex(CLIENT_TOKEN), "FX3_USAGE_FILE" to File(tmp, "usage.jsonl").path, "FX3_PROVIDER_TIMEOUT_MS" to "1000",
        )
        if (keys) { m["FX3_CLAUDE_API_KEY"] = CLAUDE_KEY; m["FX3_OPENAI_API_KEY"] = OPENAI_KEY; m["FX3_GEMINI_API_KEY"] = GEMINI_KEY }
        m.putAll(extra)
        return { m[it] }
    }

    private val pricing = PricingTable(mapOf("claude-test" to ModelPricing(3.0, 15.0), "gpt-test" to ModelPricing(1.0, 4.0)))
    private fun config(e: (String) -> String? = env()) = BackendConfig.fromEnv(e).copy(pricing = pricing)
    private val image = ImageInput("image/jpeg", java.util.Base64.getEncoder().encodeToString(ByteArray(2000) { 7 }), 1600, 1200)
    private val req = AiRequest(AiTask.LIGHTING, image, AppContext(filterIds = listOf("teal_orange")), maxOutputTokens = 1200, timeoutMs = 1000)

    // ---------------- each provider independently (wire format)
    @Test fun claudeUsesMessagesApiWithImageBlockAndToolSchema() = runBlocking {
        val c = config()
        val out = ClaudeProvider(c.providers.getValue(ProviderId.CLAUDE), pricing, Redactor(c), 1000).analyze(req)
        assertTrue(out.error?.message, out.ok)
        assertEquals(78, out.recommendation!!.imageQuality.score)
        assertEquals(1800L, out.usage.inputTokens)
        assertEquals((1800 * 3.0 + 420 * 15.0) / 1e6, out.usage.costUsd!!, 1e-12)
        val (path, body) = received.single()
        assertEquals("/v1/messages", path)
        val j = Json.parseToJsonElement(body).jsonObject
        val content = j["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals("image", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("base64", content[0].jsonObject["source"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("submit_recommendation", j["tool_choice"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(CLAUDE_KEY, receivedHeaders.single()["x-api-key"])
        assertEquals("2023-06-01", receivedHeaders.single()["anthropic-version"])
    }

    @Test fun openAiUsesResponsesApiWithInputImageAndStrictSchema() = runBlocking {
        val c = config()
        val out = OpenAiProvider(c.providers.getValue(ProviderId.OPENAI), pricing, Redactor(c), 1000).analyze(req)
        assertTrue(out.error?.message, out.ok)
        assertEquals(74, out.recommendation!!.imageQuality.score)
        val (path, body) = received.single()
        assertEquals("/v1/responses", path)
        val j = Json.parseToJsonElement(body).jsonObject
        val content = j["input"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(listOf("input_text", "input_image"), content.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        assertTrue(content[1].jsonObject["image_url"]!!.jsonPrimitive.content.startsWith("data:image/jpeg;base64,"))
        assertEquals("json_schema", j["text"]!!.jsonObject["format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Bearer $OPENAI_KEY", receivedHeaders.single()["authorization"])
    }

    @Test fun geminiUsesGenerateContentWithInlineDataAndResponseSchema() = runBlocking {
        val c = config()
        val out = GeminiProvider(c.providers.getValue(ProviderId.GEMINI), pricing, Redactor(c), 1000).analyze(req)
        assertTrue(out.error?.message, out.ok)
        assertNull("no price configured for gemini-test -> unknown, not invented", out.usage.costUsd)
        assertEquals(1290L, out.usage.inputTokens)
        val (path, body) = received.single()
        assertEquals("/v1beta/models/gemini-test:generateContent", path)
        val j = Json.parseToJsonElement(body).jsonObject
        val parts = j["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertNotNull(parts[0].jsonObject["inlineData"])
        assertEquals("application/json", j["generationConfig"]!!.jsonObject["responseMimeType"]!!.jsonPrimitive.content)
        assertEquals(GEMINI_KEY, receivedHeaders.single()["x-goog-api-key"])
    }

    // ---------------- failures
    @Test fun invalidKeysAreReportedAndRedacted() = runBlocking {
        mode = "badkey"
        val c = config()
        val r = Redactor(c)
        val claude = ClaudeProvider(c.providers.getValue(ProviderId.CLAUDE), pricing, r, 1000).analyze(req)
        val openai = OpenAiProvider(c.providers.getValue(ProviderId.OPENAI), pricing, r, 1000).analyze(req)
        val gemini = GeminiProvider(c.providers.getValue(ProviderId.GEMINI), pricing, r, 1000).analyze(req)
        listOf(claude, openai, gemini).forEach {
            assertEquals(AiErrorKind.INVALID_API_KEY, it.error!!.kind)
            listOf(CLAUDE_KEY, OPENAI_KEY, GEMINI_KEY).forEach { k -> assertFalse("key leaked: ${it.error!!.message}", it.error!!.message.contains(k)) }
        }
    }

    @Test fun timeoutsAreDetected() = runBlocking {
        mode = "timeout"
        val c = config()
        val out = ClaudeProvider(c.providers.getValue(ProviderId.CLAUDE), pricing, Redactor(c), 500).analyze(req)
        assertEquals(AiErrorKind.TIMEOUT, out.error!!.kind)
    }

    @Test fun networkFailuresAreDetected() = runBlocking {
        val c = config(env(mapOf("FX3_CLAUDE_BASE_URL" to "http://127.0.0.1:1")))
        val out = ClaudeProvider(c.providers.getValue(ProviderId.CLAUDE), pricing, Redactor(c), 1000).analyze(req)
        assertEquals(AiErrorKind.NETWORK, out.error!!.kind)
    }

    @Test fun nonSchemaAnswersAreRejected() = runBlocking {
        mode = "garbage"
        val c = config()
        val out = ClaudeProvider(c.providers.getValue(ProviderId.CLAUDE), pricing, Redactor(c), 1000).analyze(req)
        assertEquals(AiErrorKind.INVALID_RESPONSE, out.error!!.kind)
    }

    @Test fun missingKeysMeanNotConfiguredAndNoNetworkCall() = runBlocking {
        val c = config(env(keys = false))
        val out = ClaudeProvider(c.providers.getValue(ProviderId.CLAUDE), pricing, Redactor(c), 1000).analyze(req)
        assertEquals(AiErrorKind.NOT_CONFIGURED, out.error!!.kind)
        assertTrue(received.isEmpty())
    }

    // ---------------- secrets
    @Test fun keyRotationViaSecretFileWithoutRestart() {
        val f = File(tmp, "claude_key"); f.writeText("sk-ant-old-key-0000000000"); f.setLastModified(1000)
        val s = SecretSource("FX3_CLAUDE_API_KEY") { if (it == "FX3_CLAUDE_API_KEY_FILE") f.path else null }
        assertEquals("sk-ant-old-key-0000000000", s.get())
        f.writeText("sk-ant-new-key-1111111111"); f.setLastModified(2000)
        assertEquals("sk-ant-new-key-1111111111", s.get())
    }

    // ---------------- HTTP API end to end
    private fun call(server: ApiServer, method: String, path: String, body: String? = null, token: String? = CLIENT_TOKEN): Pair<Int, String> {
        val c = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) { c.doOutput = true; c.setRequestProperty("content-type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.readBytes()?.decodeToString() ?: ""
        return code to text
    }

    private val imgJson = """{"mime_type":"image/jpeg","base64":"${image.base64}","width":1600,"height":1200}"""

    @Test fun apiRequiresClientTokenAndNeverExposesKeys() {
        val server = ApiServer.create(config()).start("127.0.0.1")
        try {
            assertEquals(200, call(server, "GET", "/v1/health", token = null).first)
            assertEquals(401, call(server, "GET", "/v1/providers", token = null).first)
            assertEquals(401, call(server, "GET", "/v1/providers", token = "wrong-token-wrong-token-wrong").first)
            val (code, text) = call(server, "GET", "/v1/providers")
            assertEquals(200, code)
            listOf(CLAUDE_KEY, OPENAI_KEY, GEMINI_KEY).forEach { assertFalse(text.contains(it)) }
            assertTrue(text.contains("\"configured\":true"))
        } finally { server.stop() }
    }

    @Test fun imageIsNeverSentWithoutConsent() {
        val server = ApiServer.create(config()).start("127.0.0.1")
        try {
            val (code, text) = call(server, "POST", "/v1/analyze", """{"task":"lighting","providers":["claude","gemini"],"consented_providers":["claude"],"image":$imgJson}""")
            assertEquals(200, code)
            val res = Json.parseToJsonElement(text).jsonObject["outcomes"]!!.jsonArray.map { it.jsonObject }
            assertEquals("consent_missing", res.first { it["provider"]!!.jsonPrimitive.content == "gemini" }["error"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
            assertTrue(received.none { it.first.contains("generateContent") }) // nothing reached Gemini
            assertTrue(received.any { it.first == "/v1/messages" })
            // automatic routing without any consent is blocked before any upload
            received.clear()
            val (c2, _) = call(server, "POST", "/v1/analyze", """{"task":"lighting","selection":"auto","consented_providers":[],"image":$imgJson}""")
            assertEquals(409, c2); assertTrue(received.isEmpty())
        } finally { server.stop() }
    }

    @Test fun collaborationAcrossAllThreeMergesAndTracksUsage() {
        val server = ApiServer.create(config()).start("127.0.0.1")
        try {
            val (code, text) = call(server, "POST", "/v1/analyze", """{"task":"lighting","providers":["claude","openai","gemini"],"consented_providers":["claude","openai","gemini"],"image":$imgJson,"context":{"filter_ids":[]}}""")
            assertEquals(text, 200, code)
            val j = Json.parseToJsonElement(text).jsonObject
            assertEquals(3, j["outcomes"]!!.jsonArray.count { it.jsonObject["error"]?.toString() == "null" })
            val report = j["report"]!!.jsonObject
            assertTrue(report["quality"]!!.jsonObject["disagree"]!!.jsonPrimitive.content.toBoolean()) // 78 vs 74 vs 50
            assertTrue(report["groups"]!!.jsonArray.any { it.jsonObject["kind"]!!.jsonPrimitive.content == "agreement" })
            val (uc, usage) = call(server, "GET", "/v1/usage")
            assertEquals(200, uc)
            val rows = Json.parseToJsonElement(usage).jsonArray.map { it.jsonObject }
            assertEquals(3, rows.size)
            assertEquals("1", rows.first { it["provider"]!!.jsonPrimitive.content == "gemini" }["requests_without_cost"]!!.jsonPrimitive.content)
            // no keys, prompts or image data in the usage log or server log
            val log = File(tmp, "usage.jsonl").readText() + logLines.joinToString("\n")
            listOf(CLAUDE_KEY, OPENAI_KEY, GEMINI_KEY, image.base64).forEach { assertFalse(log.contains(it)) }
        } finally { server.stop() }
    }

    @Test fun failedProviderOffersFallbackWithoutRunningIt() {
        val server = ApiServer.create(config(env(mapOf("FX3_CLAUDE_BASE_URL" to "http://127.0.0.1:1")))).start("127.0.0.1")
        try {
            val (code, text) = call(server, "POST", "/v1/analyze", """{"task":"pose","providers":["claude"],"consented_providers":["claude"],"image":$imgJson}""")
            assertEquals(200, code)
            val j = Json.parseToJsonElement(text).jsonObject
            assertEquals(setOf("openai", "gemini"), j["fallback_candidates"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
            assertTrue(received.isEmpty())
        } finally { server.stop() }
    }

    @Test fun connectionTestAndEstimateAndBackgroundGeneration() {
        val server = ApiServer.create(config()).start("127.0.0.1")
        try {
            val (tc, tt) = call(server, "POST", "/v1/providers/claude/test")
            assertEquals(200, tc); assertTrue(tt.contains("\"ok\":true"))
            val (ec, et) = call(server, "POST", "/v1/estimate", """{"task":"lighting","selection":"all","width":1600,"height":1200}""")
            assertEquals(200, ec); assertTrue(et, et.contains("\"total_usd\":null")) // gemini price unknown -> total unknown
            val (gc, gt) = call(server, "POST", "/v1/backgrounds/generate", """{"provider":"gemini","prompt":"soft grey studio backdrop"}""")
            assertEquals(gt, 200, gc); assertTrue(gt.contains("image_base64"))
            val genBody = received.last { it.first.contains("gemini-img") }.second
            assertFalse("no customer image in generation request", genBody.contains(image.base64))
            assertEquals(409, call(server, "POST", "/v1/backgrounds/generate", """{"provider":"claude","prompt":"x"}""").first)
        } finally { server.stop() }
    }

    @Test fun rateLimitPerClientToken() {
        var now = 0L
        val l = com.fx3studio.backend.security.RateLimiter(3) { now }
        repeat(3) { assertTrue(l.tryAcquire("a")) }
        assertFalse(l.tryAcquire("a")); assertTrue("other clients unaffected", l.tryAcquire("b"))
        now += 20_000; assertTrue("refills over time", l.tryAcquire("a"))
        val server = ApiServer.create(config(env(mapOf("FX3_RATE_LIMIT_PER_MINUTE" to "2")))).start("127.0.0.1")
        try {
            assertEquals(200, call(server, "GET", "/v1/providers").first)
            assertEquals(200, call(server, "GET", "/v1/providers").first)
            assertEquals(429, call(server, "GET", "/v1/providers").first)
        } finally { server.stop() }
    }

    // ---------------- optional live tests (real APIs, real keys)
    @Test fun liveProvidersWhenCredentialsConfigured() = runBlocking {
        assumeTrue("set FX3_LIVE_TESTS=1 and FX3_*_API_KEY to run", System.getenv("FX3_LIVE_TESTS") == "1")
        val c = BackendConfig.fromEnv()
        val r = Redactor(c)
        val providers = listOf(ClaudeProvider(c.providers.getValue(ProviderId.CLAUDE), c.pricing, r, 60_000),
            OpenAiProvider(c.providers.getValue(ProviderId.OPENAI), c.pricing, r, 60_000), GeminiProvider(c.providers.getValue(ProviderId.GEMINI), c.pricing, r, 60_000))
        for (p in providers.filter { it.isConfigured }) {
            val out = p.analyze(AiRequest(AiTask.POSE, null, userPrompt = "Seated corporate headshot, subject looks stiff."))
            println("${p.id}: ok=${out.ok} ${out.error?.message ?: ""} usage=${out.usage}")
            assertTrue(out.error?.message, out.ok)
        }
    }
}
