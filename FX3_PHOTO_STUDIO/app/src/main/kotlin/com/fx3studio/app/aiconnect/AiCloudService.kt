package com.fx3studio.app.aiconnect

import com.fx3studio.aicore.AiTask
import com.fx3studio.aicore.AppContext
import com.fx3studio.aicore.CollaborationResult
import com.fx3studio.aicore.ProviderId
import com.fx3studio.aicore.ProviderSelection
import com.fx3studio.aicore.api.AnalyzeRequest
import com.fx3studio.aicore.api.ApiImage
import com.fx3studio.aicore.api.EstimateRequest
import com.fx3studio.aicore.api.EstimateResponse
import com.fx3studio.aicore.api.GenerateBackgroundRequest
import com.fx3studio.aicore.api.GenerateBackgroundResponse
import com.fx3studio.aicore.api.ProviderInfo
import com.fx3studio.aicore.api.TestResult
import com.fx3studio.data.db.AiUsageDao
import com.fx3studio.data.db.AiUsageEntity
import com.fx3studio.domain.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Calendar

class AiCloudException(val userMessage: String, val kind: Kind) : Exception(userMessage) {
    enum class Kind { LOCAL_ONLY, NOT_CONFIGURED, CONSENT, UNAUTHORIZED, NETWORK, TIMEOUT, SERVER, BLOCKED, BUDGET }
}

/** Raw HTTP transport (replaced by a fake in unit tests). */
interface HttpTransport {
    /** Returns status code and body. Throws IOException on network errors. */
    fun request(method: String, url: String, token: String, body: String?, timeoutMs: Int): Pair<Int, String>
}

class UrlConnectionTransport : HttpTransport {
    override fun request(method: String, url: String, token: String, body: String?, timeoutMs: Int): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 15_000; c.readTimeout = timeoutMs
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(body.toByteArray().size)
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
            return code to text
        } finally { c.disconnect() }
    }
}

data class BudgetStatus(val scope: String, val budgetUsd: Double, val spentKnownUsd: Double, val warnPercent: Int) {
    val fraction get() = if (budgetUsd <= 0) 0.0 else spentKnownUsd / budgetUsd
    val warning get() = fraction * 100 >= warnPercent
    val exceeded get() = spentKnownUsd >= budgetUsd
}

/**
 * Client of the FX3 AI backend. Enforces locally (and the backend enforces again):
 *  * no network call in local-only mode, * HTTPS only, * no image without explicit per-provider consent,
 *  * images are resized before upload when configured. Usage returned by the backend is recorded locally.
 */
class AiCloudService(
    private val settings: () -> AppSettings,
    private val tokens: TokenStore,
    private val usageDao: AiUsageDao,
    private val transport: HttpTransport = UrlConnectionTransport(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    val isConfigured: Boolean get() = settings().aiBackendUrl.startsWith("https://") && tokens.hasToken
    val isLocalOnly: Boolean get() = settings().offlineMode

    fun enabledProviders(): Set<ProviderId> = settings().aiEnabledProviders.mapNotNull(ProviderId::fromWire).toSet()

    private suspend inline fun <reified T> call(method: String, path: String, body: String?, timeoutMs: Int = 120_000): T = withContext(Dispatchers.IO) {
        val s = settings()
        if (s.offlineMode) throw AiCloudException("Local-only mode is on: cloud AI is disabled.", AiCloudException.Kind.LOCAL_ONLY)
        val base = s.aiBackendUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) throw AiCloudException("Set an HTTPS backend URL in the AI Connection Center.", AiCloudException.Kind.NOT_CONFIGURED)
        val token = tokens.read() ?: throw AiCloudException("No backend access token stored.", AiCloudException.Kind.NOT_CONFIGURED)
        val (code, text) = try { transport.request(method, base + path, token, body, timeoutMs) } catch (e: SocketTimeoutException) {
            throw AiCloudException("The AI backend did not answer in time.", AiCloudException.Kind.TIMEOUT)
        } catch (e: IOException) {
            throw AiCloudException("Cannot reach the AI backend (${e.javaClass.simpleName}). Check the network.", AiCloudException.Kind.NETWORK)
        }
        when (code) {
            in 200..299 -> runCatching { json.decodeFromString<T>(text) }.getOrElse { throw AiCloudException("Unexpected backend response.", AiCloudException.Kind.SERVER) }
            401, 403 -> throw AiCloudException("The backend rejected the access token.", AiCloudException.Kind.UNAUTHORIZED)
            409 -> throw AiCloudException(errorText(text), AiCloudException.Kind.BLOCKED)
            413 -> throw AiCloudException("Photo too large for the backend; lower the upload size.", AiCloudException.Kind.SERVER)
            else -> throw AiCloudException("Backend error $code: ${errorText(text)}", AiCloudException.Kind.SERVER)
        }
    }

    private fun errorText(t: String) = runCatching { json.decodeFromString<com.fx3studio.aicore.api.ErrorBody>(t).error }.getOrDefault(t.take(200))

    suspend fun providers(): List<ProviderInfo> = call("GET", "/v1/providers", null, 20_000)

    suspend fun test(id: ProviderId): TestResult {
        val r: TestResult = call("POST", "/v1/providers/${id.wireName}/test", "{}", 60_000)
        record(id.wireName, r.model, "test", r.usage, r.durationMs, r.ok, r.error?.kind?.name)
        return r
    }

    suspend fun estimate(task: AiTask, selection: ProviderSelection, w: Int?, h: Int?, hasImage: Boolean): EstimateResponse =
        call("POST", "/v1/estimate", json.encodeToString(EstimateRequest(task, selection, w, h, hasImage, enabledProviders().toList())), 20_000)

    /**
     * Runs an analysis. [jpeg] must already be resized/encoded by [ImageUploadPreparer]. The photo is sent only to
     * providers in [consented]; with an image and no consent nothing leaves the device.
     */
    suspend fun analyze(
        task: AiTask, providers: List<ProviderId>, selection: ProviderSelection?, consented: Set<ProviderId>,
        image: PreparedImage?, context: AppContext, prompt: String = "",
    ): CollaborationResult {
        if (image != null) {
            val targets = if (providers.isNotEmpty()) providers.toSet() else consented
            if (consented.isEmpty() || !consented.containsAll(targets))
                throw AiCloudException("Consent is required for every provider that receives the photo.", AiCloudException.Kind.CONSENT)
        }
        val req = AnalyzeRequest(
            task = task, providers = providers, selection = selection, consentedProviders = consented.toList(),
            image = image?.let { ApiImage("image/jpeg", it.base64, it.width, it.height) }, context = context, prompt = prompt,
            enabledProviders = enabledProviders().toList(),
        )
        val result: CollaborationResult = call("POST", "/v1/analyze", json.encodeToString(req), 180_000)
        result.outcomes.filter { it.error?.kind?.name !in setOf("CONSENT_MISSING", "NOT_CONFIGURED", "DISABLED") }.forEach {
            record(it.provider.wireName, it.model, task.wire, it.usage, it.durationMs, it.ok, it.error?.kind?.name)
        }
        return result
    }

    /** Generates a background plate from a text prompt. No customer photograph is uploaded. */
    suspend fun generateBackground(provider: ProviderId, prompt: String, landscape: Boolean): GenerateBackgroundResponse {
        val t0 = clock()
        val r: GenerateBackgroundResponse = call("POST", "/v1/backgrounds/generate", json.encodeToString(GenerateBackgroundRequest(provider, prompt, landscape)), 180_000)
        record(provider.wireName, r.model, "generate_background", r.usage, clock() - t0, true, null)
        return r
    }

    private suspend fun record(provider: String, model: String, task: String, u: com.fx3studio.aicore.Usage, duration: Long, ok: Boolean, error: String?) {
        usageDao.insert(AiUsageEntity(0, clock(), provider, model, task, u.inputTokens, u.outputTokens, u.costUsd, duration, ok, error))
    }

    fun monthRange(now: Long = clock()): Pair<Long, Long> {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val from = c.timeInMillis; c.add(Calendar.MONTH, 1)
        return from to c.timeInMillis
    }

    /** Budget checks use only KNOWN costs; unknown costs are reported separately in the dashboard. */
    suspend fun budgets(): List<BudgetStatus> {
        val s = settings(); val (from, to) = monthRange()
        return s.aiBudgetsUsd.filterValues { it > 0 }.map { (scope, budget) ->
            BudgetStatus(scope, budget, usageDao.knownCost(from, to, if (scope == "total") "" else scope), s.aiBudgetWarnPercent)
        }
    }

    /** Budgets that would be exceeded if [estimates] (provider -> USD) were spent now. */
    suspend fun budgetViolations(estimates: Map<String, Double?>): List<BudgetStatus> {
        val b = budgets()
        val total = estimates.values.filterNotNull().sum()
        return b.filter { st ->
            val add = if (st.scope == "total") total else estimates[st.scope] ?: 0.0
            st.spentKnownUsd + add >= st.budgetUsd
        }
    }
}
