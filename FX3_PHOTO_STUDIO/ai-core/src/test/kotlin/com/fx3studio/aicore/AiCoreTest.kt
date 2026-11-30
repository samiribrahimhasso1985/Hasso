package com.fx3studio.aicore

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MOCK providers only – these tests never call a real API. */
class AiCoreTest {
    private val json = Json { encodeDefaults = true }
    private val img = ImageInput("image/jpeg", "AAAA", 1600, 1200)

    private fun rec(cat: RecCategory, title: String, desc: String, p: Priority = Priority.MEDIUM, conf: Double = 0.7, at: ActionType = ActionType.NONE, av: String = "") =
        Recommendation(cat, title, desc, p, conf, at, av)

    private fun pr(provider: ProviderId, score: Int, vararg recs: Recommendation) =
        ProviderRecommendation(provider.wireName, "photo_analysis", ImageQuality(score, "sharp eyes", "balanced"), recs.toList(), listOf("2D image only"))

    class MockProvider(override val id: ProviderId, var result: (AiRequest) -> ProviderOutcome, override val isConfigured: Boolean = true, val delayMs: Long = 0) : AiProvider {
        override val model = "mock-${id.wireName}"
        override val capabilities = ProviderCapabilities()
        var calls = 0
        override suspend fun analyze(request: AiRequest): ProviderOutcome { calls++; if (delayMs > 0) delay(delayMs); return result(request) }
        override suspend fun ping() = ProviderOutcome(id, model, error = null, recommendation = null)
    }

    // ---------------- validation
    @Test fun validResponsePasses() {
        val raw = "Here you go:\n```json\n" + json.encodeToString(pr(ProviderId.CLAUDE, 82, rec(RecCategory.LIGHTING, "Lower fill", "Reduce fill light by one stop", at = ActionType.EDIT, av = "shadows=-0.2"))) + "\n```"
        val v = ResponseValidator.validate(raw, ProviderId.CLAUDE, AiTask.PHOTO_ANALYSIS)
        assertTrue(v.errors.isEmpty()); assertEquals(82, v.value!!.imageQuality.score)
    }

    @Test fun invalidResponsesAreRejectedNotRepaired() {
        val badScore = json.encodeToString(pr(ProviderId.OPENAI, 140, rec(RecCategory.POSE, "Chin", "Chin down")))
        assertNull(ResponseValidator.validate(badScore, ProviderId.OPENAI, AiTask.PHOTO_ANALYSIS).value)
        val badConf = json.encodeToString(pr(ProviderId.OPENAI, 50, rec(RecCategory.POSE, "Chin", "Chin down", conf = 1.7)))
        assertNull(ResponseValidator.validate(badConf, ProviderId.OPENAI, AiTask.PHOTO_ANALYSIS).value)
        assertNull(ResponseValidator.validate("I cannot help with that", ProviderId.GEMINI, AiTask.POSE).value)
        assertNull(ResponseValidator.validate("{\"provider\":\"gemini\"}", ProviderId.GEMINI, AiTask.POSE).value)
        assertNull(ResponseValidator.validate(json.encodeToString(pr(ProviderId.GEMINI, 50)), ProviderId.GEMINI, AiTask.PHOTO_ANALYSIS).value)
    }

    @Test fun providerLabelCannotBeSpoofedAndUnknownActionsAreNeutralised() {
        val raw = json.encodeToString(pr(ProviderId.OPENAI, 70, rec(RecCategory.FILTER, "Use teal", "Teal grade", at = ActionType.FILTER, av = "does_not_exist")))
        val v = ResponseValidator.validate(raw, ProviderId.GEMINI, AiTask.PHOTO_ANALYSIS, allowedFilters = setOf("teal_orange"))
        assertEquals("gemini", v.value!!.provider)
        assertEquals(ActionType.NONE, v.value!!.recommendations[0].actionType)
        assertTrue(v.warnings.isNotEmpty())
    }

    @Test fun editActionParsingClamps() {
        assertEquals(mapOf("exposure" to 2f, "contrast" to -1f), EditActionParser.parse("exposure=5; contrast=-3; bogus=1"))
        assertTrue(EditActionParser.parse("make it nice").isEmpty())
    }

    @Test fun schemasDifferPerProviderDialect() {
        val strict = RecommendationSchema.schema(RecommendationSchema.Dialect.JSON_SCHEMA_STRICT).toString()
        val gemini = RecommendationSchema.schema(RecommendationSchema.Dialect.OPENAPI_GEMINI).toString()
        assertTrue(strict.contains("\"additionalProperties\":false") && strict.contains("\"type\":\"object\""))
        assertTrue(!gemini.contains("additionalProperties") && gemini.contains("\"type\":\"OBJECT\""))
    }

    // ---------------- merging
    @Test fun mergerFindsAgreementSingleAndConflictWithoutInventingConsensus() {
        val claude = pr(ProviderId.CLAUDE, 80,
            rec(RecCategory.LIGHTING, "Move key light higher", "Raise the key light to create a catchlight in both eyes", Priority.HIGH),
            rec(RecCategory.COLOR, "Warmer white balance", "Make the image warmer to flatter skin tones"),
            rec(RecCategory.POSE, "Turn shoulders", "Angle shoulders 30 degrees away from camera"))
        val gemini = pr(ProviderId.GEMINI, 55,
            rec(RecCategory.LIGHTING, "Raise key light", "Key light should be raised so both eyes get a catchlight", Priority.MEDIUM),
            rec(RecCategory.COLOR, "Cooler white balance", "Make the image cooler; skin looks too orange"),
            rec(RecCategory.BACKGROUND, "Darker backdrop", "Use a charcoal background for separation"))
        val report = RecommendationMerger().merge(listOf(claude, gemini))
        val byKind = report.groups.groupBy { it.kind }
        assertEquals(1, byKind[AgreementKind.AGREEMENT]!!.size)
        assertEquals(setOf("claude", "gemini"), byKind[AgreementKind.AGREEMENT]!![0].providers.toSet())
        assertEquals(Priority.HIGH, byKind[AgreementKind.AGREEMENT]!![0].priority)
        assertEquals(1, byKind[AgreementKind.CONFLICT]!!.size)
        assertEquals(RecCategory.COLOR, byKind[AgreementKind.CONFLICT]!![0].category)
        assertEquals(2, byKind[AgreementKind.SINGLE_PROVIDER]!!.size)
        assertTrue("scores 80 vs 55 must be flagged", report.quality.disagree)
        assertEquals(mapOf("claude" to 80, "gemini" to 55), report.quality.scores)
        // every input recommendation appears exactly once
        assertEquals(6, report.groups.sumOf { it.items.size })
    }

    @Test fun opposingEditActionsAreConflicts() {
        val a = rec(RecCategory.EXPOSURE, "Exposure", "Adjust exposure", at = ActionType.EDIT, av = "exposure=0.5")
        val b = rec(RecCategory.EXPOSURE, "Exposure", "Adjust exposure", at = ActionType.EDIT, av = "exposure=-0.3")
        assertTrue(RecommendationMerger().conflicts(a, b))
    }

    // ---------------- routing
    private val allOk = ProviderId.entries.map { ProviderStatus(it, configured = true, enabled = true, model = "m-${it.wireName}") }

    @Test fun manualSelectionRequiresConsentForImages() {
        val r = AiRoutingEngine().route(ProviderSelection.CLAUDE_ONLY, AiTask.LIGHTING, allOk, consented = emptySet(), hasImage = true)
        assertTrue(r is RoutingDecision.Blocked && r.needsConsentFor == setOf(ProviderId.CLAUDE))
        val ok = AiRoutingEngine().route(ProviderSelection.CLAUDE_ONLY, AiTask.LIGHTING, allOk, setOf(ProviderId.CLAUDE), true)
        assertEquals(listOf(ProviderId.CLAUDE), (ok as RoutingDecision.Run).providers)
        assertEquals(OperatingMode.MANUAL, ok.mode)
    }

    @Test fun unconfiguredProvidersAreNeverRouted() {
        val st = allOk.map { if (it.id == ProviderId.GEMINI) it.copy(configured = false) else it }
        assertTrue(AiRoutingEngine().route(ProviderSelection.ALL, AiTask.PHOTO_ANALYSIS, st, ProviderId.entries.toSet(), true) is RoutingDecision.Blocked)
        val auto = AiRoutingEngine().route(ProviderSelection.AUTOMATIC, AiTask.BACKGROUND, st, ProviderId.entries.toSet(), true) as RoutingDecision.Run
        assertEquals(listOf(ProviderId.OPENAI), auto.providers) // Gemini preferred for background but unavailable
    }

    @Test fun automaticOnlyPicksConsentedProvidersAndPrefersCheaperWhenPricesKnown() {
        val auto = AiRoutingEngine().route(ProviderSelection.AUTOMATIC, AiTask.LIGHTING, allOk, setOf(ProviderId.OPENAI), true) as RoutingDecision.Run
        assertEquals(listOf(ProviderId.OPENAI), auto.providers)
        val pricing = PricingTable(mapOf("m-claude" to ModelPricing(10.0, 50.0), "m-gemini" to ModelPricing(0.5, 2.0)))
        val cheap = AiRoutingEngine(pricing).route(ProviderSelection.AUTOMATIC, AiTask.LIGHTING, allOk, ProviderId.entries.toSet(), true, 1600, 1200) as RoutingDecision.Run
        assertEquals(listOf(ProviderId.GEMINI), cheap.providers)
    }

    @Test fun costIsUnknownWithoutPricingAndComputedWithIt() {
        val noPrice = AiRoutingEngine().route(ProviderSelection.ALL, AiTask.PHOTO_ANALYSIS, allOk, ProviderId.entries.toSet(), true, 1600, 1200) as RoutingDecision.Run
        assertNull(noPrice.estimatedCostUsd); assertFalse(noPrice.costKnownForAll)
        val table = PricingTable(mapOf("m" to ModelPricing(3.0, 15.0)))
        assertEquals(3.0 * 1000 / 1e6 + 15.0 * 500 / 1e6, table.cost("m", Usage(1000, 500))!!, 1e-12)
        assertNull(table.cost("m", Usage(1000, null)))
        assertNull(table.cost("other", Usage(1000, 500)))
        assertTrue(ImageTokenEstimator.estimate(ProviderId.CLAUDE, 1568, 1176) in 2400..2500)
    }

    // ---------------- orchestrator
    private fun success(id: ProviderId, score: Int) = { _: AiRequest ->
        ProviderOutcome(id, "mock", pr(id, score, rec(RecCategory.LIGHTING, "Raise key light", "Raise key light for catchlights")), usage = Usage(1000, 200))
    }

    @Test fun collaborationRunsAllInParallelAndMerges() = runTest {
        val mocks = ProviderId.entries.associateWith { MockProvider(it, success(it, 70), delayMs = 1000) }
        val o = MultiAiOrchestrator(mocks, AiRoutingEngine())
        val start = testScheduler.currentTime
        val res = o.run(AiRequest(AiTask.LIGHTING, img), ProviderId.entries, ProviderId.entries.toSet(), OperatingMode.COLLABORATION)
        assertEquals(1000L, testScheduler.currentTime - start) // parallel, not 3000
        assertEquals(3, res.outcomes.count { it.ok })
        assertEquals(AgreementKind.AGREEMENT, res.report!!.groups.single().kind)
    }

    @Test fun failureOffersFallbackButNeverRunsItAutomatically() = runTest {
        val claude = MockProvider(ProviderId.CLAUDE, { ProviderOutcome(ProviderId.CLAUDE, "m", error = AiError(AiErrorKind.TIMEOUT, "timed out")) })
        val gemini = MockProvider(ProviderId.GEMINI, success(ProviderId.GEMINI, 60))
        val openai = MockProvider(ProviderId.OPENAI, success(ProviderId.OPENAI, 60))
        val o = MultiAiOrchestrator(mapOf(ProviderId.CLAUDE to claude, ProviderId.GEMINI to gemini, ProviderId.OPENAI to openai), AiRoutingEngine())
        val res = o.run(AiRequest(AiTask.LIGHTING, img), listOf(ProviderId.CLAUDE), setOf(ProviderId.CLAUDE), OperatingMode.MANUAL)
        assertNull(res.report)
        assertEquals(AiErrorKind.TIMEOUT, res.outcomes.single().error!!.kind)
        assertEquals(setOf(ProviderId.GEMINI, ProviderId.OPENAI), res.fallbackCandidates.toSet())
        assertEquals(0, gemini.calls); assertEquals(0, openai.calls)
    }

    @Test fun orchestratorRefusesUnconsentedImageUpload() = runTest {
        val claude = MockProvider(ProviderId.CLAUDE, success(ProviderId.CLAUDE, 70))
        val o = MultiAiOrchestrator(mapOf(ProviderId.CLAUDE to claude), AiRoutingEngine())
        val res = o.run(AiRequest(AiTask.LIGHTING, img), listOf(ProviderId.CLAUDE), consented = emptySet(), mode = OperatingMode.MANUAL)
        assertEquals(AiErrorKind.CONSENT_MISSING, res.outcomes.single().error!!.kind)
        assertEquals(0, claude.calls)
        // text-only requests need no image consent
        val text = o.run(AiRequest(AiTask.POSE, null), listOf(ProviderId.CLAUDE), emptySet(), OperatingMode.MANUAL)
        assertTrue(text.outcomes.single().ok)
    }

    @Test fun disabledAndUnconfiguredProvidersReportErrors() = runTest {
        val claude = MockProvider(ProviderId.CLAUDE, success(ProviderId.CLAUDE, 70), isConfigured = false)
        val o = MultiAiOrchestrator(mapOf(ProviderId.CLAUDE to claude), AiRoutingEngine())
        val res = o.run(AiRequest(AiTask.POSE, null), listOf(ProviderId.CLAUDE, ProviderId.GEMINI), emptySet(), OperatingMode.COLLABORATION)
        assertTrue(res.outcomes.all { it.error?.kind == AiErrorKind.NOT_CONFIGURED })
        assertNotNull(res)
    }

    @Test fun selectorCoversEightOptions() {
        assertEquals(8, ProviderSelection.entries.size)
        assertEquals(OperatingMode.AUTOMATIC, ProviderSelection.AUTOMATIC.mode)
        assertEquals(OperatingMode.COLLABORATION, ProviderSelection.CLAUDE_GEMINI.mode)
        assertEquals(ProviderSelection.CLAUDE_GEMINI, DirectorDefaults.defaults[AiTask.LIGHTING])
    }
}
