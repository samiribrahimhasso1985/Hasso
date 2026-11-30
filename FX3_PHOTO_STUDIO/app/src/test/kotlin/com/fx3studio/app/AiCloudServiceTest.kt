package com.fx3studio.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.fx3studio.aicore.AiTask
import com.fx3studio.aicore.AppContext
import com.fx3studio.aicore.ProviderId
import com.fx3studio.aicore.ProviderSelection
import com.fx3studio.app.aiconnect.AiCloudException
import com.fx3studio.app.aiconnect.AiCloudService
import com.fx3studio.app.aiconnect.HttpTransport
import com.fx3studio.app.aiconnect.PreparedImage
import com.fx3studio.app.aiconnect.TokenStore
import com.fx3studio.data.db.StudioDatabase
import com.fx3studio.domain.settings.AppSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** MOCK transport: verifies the app-side contract without any network or real provider. */
@RunWith(RobolectricTestRunner::class)
class AiCloudServiceTest {
    private lateinit var db: StudioDatabase
    private var settings = AppSettings(offlineMode = false, aiBackendUrl = "https://ai.example.test")
    private val calls = mutableListOf<Triple<String, String, String?>>()
    private var response: (String) -> Pair<Int, String> = { 200 to "{}" }
    private var fail: IOException? = null
    private val token = object : TokenStore {
        var t: String? = "app-token-0123456789-abcdefghij"
        override fun read() = t
        override fun write(token: String) { t = token }
        override fun clear() { t = null }
    }
    private val transport = object : HttpTransport {
        override fun request(method: String, url: String, token: String, body: String?, timeoutMs: Int): Pair<Int, String> {
            fail?.let { throw it }
            calls += Triple(method, url, body)
            return response(url)
        }
    }
    private lateinit var svc: AiCloudService
    private val image = PreparedImage("QUJD", 1600, 1200, 3)

    private val okResult = """{"task":"lighting","mode":"COLLABORATION","outcomes":[
        {"provider":"claude","model":"claude-x","recommendation":{"provider":"claude","task":"lighting","image_quality":{"score":80,"sharpness":"ok","exposure":"ok"},
          "recommendations":[{"category":"lighting","title":"Raise key","description":"Raise key light","priority":"high","confidence":0.7}],"limitations":[]},
          "usage":{"input_tokens":1000,"output_tokens":200,"cost_usd":0.006},"duration_ms":900},
        {"provider":"gemini","model":"gemini-x","usage":{"input_tokens":900,"output_tokens":150},"duration_ms":700,
          "recommendation":{"provider":"gemini","task":"lighting","image_quality":{"score":75,"sharpness":"ok","exposure":"ok"},
          "recommendations":[{"category":"lighting","title":"Raise key light","description":"Raise the key light","priority":"medium","confidence":0.6}],"limitations":[]}}],
        "report":null,"fallback_candidates":[]}"""

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), StudioDatabase::class.java).allowMainThreadQueries().build()
        svc = AiCloudService({ settings }, token, db.aiUsage(), transport)
    }

    @After fun tearDown() = db.close()

    private suspend fun expect(kind: AiCloudException.Kind, block: suspend () -> Unit) {
        try { block(); fail("expected $kind") } catch (e: AiCloudException) { assertEquals(kind, e.kind) }
    }

    @Test fun localOnlyModeBlocksAllNetworkUse() = runTest {
        settings = settings.copy(offlineMode = true)
        expect(AiCloudException.Kind.LOCAL_ONLY) { svc.providers() }
        expect(AiCloudException.Kind.LOCAL_ONLY) { svc.analyze(AiTask.LIGHTING, listOf(ProviderId.CLAUDE), null, setOf(ProviderId.CLAUDE), image, AppContext()) }
        assertTrue(calls.isEmpty())
    }

    @Test fun httpsBackendAndTokenAreRequired() = runTest {
        settings = settings.copy(aiBackendUrl = "http://insecure.example")
        expect(AiCloudException.Kind.NOT_CONFIGURED) { svc.providers() }
        settings = settings.copy(aiBackendUrl = "https://ok.example"); token.clear()
        expect(AiCloudException.Kind.NOT_CONFIGURED) { svc.providers() }
        assertFalse(svc.isConfigured)
        assertTrue(calls.isEmpty())
    }

    @Test fun photoIsNeverSentWithoutConsentForEveryTarget() = runTest {
        expect(AiCloudException.Kind.CONSENT) { svc.analyze(AiTask.LIGHTING, listOf(ProviderId.CLAUDE, ProviderId.GEMINI), null, setOf(ProviderId.CLAUDE), image, AppContext()) }
        expect(AiCloudException.Kind.CONSENT) { svc.analyze(AiTask.LIGHTING, emptyList(), ProviderSelection.AUTOMATIC, emptySet(), image, AppContext()) }
        assertTrue(calls.isEmpty())
    }

    @Test fun analyzeSendsConsentListAndRecordsUsageWithoutInventingCosts() = runTest {
        response = { 200 to okResult }
        val r = svc.analyze(AiTask.LIGHTING, listOf(ProviderId.CLAUDE, ProviderId.GEMINI), null, setOf(ProviderId.CLAUDE, ProviderId.GEMINI), image, AppContext())
        assertEquals(2, r.outcomes.size)
        val body = calls.single().third!!
        assertTrue(body.contains("\"consented_providers\":[\"claude\",\"gemini\"]"))
        assertTrue(calls.single().second == "https://ai.example.test/v1/analyze")
        val (from, to) = svc.monthRange()
        val rows = db.aiUsage().observeSummary(from, to).first()
        assertEquals(2, rows.size)
        val gemini = rows.first { it.provider == "gemini" }
        assertEquals(1, gemini.unknownCostRequests) // no cost reported -> unknown, not 0
        assertEquals(0.006, db.aiUsage().knownCost(from, to, ""), 1e-9)
        assertTrue(db.aiUsage().observeLastSuccess("claude").first() != null)
    }

    @Test fun errorsAreMappedToClearMessages() = runTest {
        response = { 401 to """{"error":"unauthorized"}""" }
        expect(AiCloudException.Kind.UNAUTHORIZED) { svc.providers() }
        response = { 409 to """{"error":"Consent required before uploading the photo","kind":"blocked"}""" }
        expect(AiCloudException.Kind.BLOCKED) { svc.estimate(AiTask.POSE, ProviderSelection.ALL, 100, 100, true) }
        response = { 500 to "oops" }
        expect(AiCloudException.Kind.SERVER) { svc.providers() }
        fail = java.net.UnknownHostException("ai.example.test")
        expect(AiCloudException.Kind.NETWORK) { svc.providers() }
        fail = java.net.SocketTimeoutException("read timed out")
        expect(AiCloudException.Kind.TIMEOUT) { svc.providers() }
    }

    @Test fun budgetsUseKnownCostsAndDetectViolations() = runTest {
        response = { 200 to okResult }
        svc.analyze(AiTask.LIGHTING, listOf(ProviderId.CLAUDE, ProviderId.GEMINI), null, setOf(ProviderId.CLAUDE, ProviderId.GEMINI), image, AppContext())
        settings = settings.copy(aiBudgetsUsd = mapOf("total" to 0.01, "claude" to 1.0), aiBudgetWarnPercent = 50)
        val b = svc.budgets()
        val total = b.first { it.scope == "total" }
        assertTrue(total.warning); assertFalse(total.exceeded)
        assertEquals(listOf("total"), svc.budgetViolations(mapOf("claude" to 0.005, "gemini" to null)).map { it.scope })
        assertTrue(svc.budgetViolations(mapOf("claude" to 0.001)).isEmpty())
    }

    @Test fun tokenIsSentOnlyAsBearerHeaderNeverInBodies() = runTest {
        response = { 200 to okResult }
        svc.analyze(AiTask.LIGHTING, listOf(ProviderId.CLAUDE), null, setOf(ProviderId.CLAUDE), image, AppContext())
        assertFalse(calls.single().third!!.contains(token.t!!))
        assertNull(settings.toString().takeIf { it.contains(token.t!!) })
    }
}
