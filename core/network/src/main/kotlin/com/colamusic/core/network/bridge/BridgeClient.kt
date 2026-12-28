package com.colamusic.core.network.bridge

import com.colamusic.core.common.Outcome
import com.colamusic.core.common.outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * HTTP client for the user's optional self-hosted fnOS Bridge service.
 *
 * Security hardening:
 * - Uses a dedicated OkHttp client with automatic redirects disabled so `X-Bridge-Key`
 *   is NEVER forwarded across hosts or over an HTTPS→HTTP downgrade.
 * - Uses the plain OkHttp stack so Subsonic/Emby/Plex interceptors never interfere.
 * - Never includes the API key in log output or exception messages.
 */
@Singleton
class BridgeClient @Inject constructor(
    @Named("plain") private val http: OkHttpClient,
    private val json: Json,
    private val store: BridgeConfigStore,
) {
    private val bridgeHttp: OkHttpClient = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun currentConfig(): BridgeConfig = store.current()

    suspend fun status(overrideConfig: BridgeConfig? = null): Outcome<BridgeStatusResponse> =
        executeJson(
            config = overrideConfig ?: store.current(),
            pathSegments = listOf("api", "v1", "status"),
            method = "GET",
        ) { body -> json.decodeFromString<BridgeStatusResponse>(body) }

    suspend fun search(query: String, sites: List<String>? = null): Outcome<PtSearchResponse> {
        val params = buildMap {
            put("q", query.trim())
            if (!sites.isNullOrEmpty()) put("sites", sites.joinToString(","))
        }
        return executeJson(
            config = store.current(),
            pathSegments = listOf("api", "v1", "search"),
            queryParams = params,
            method = "GET",
        ) { body -> json.decodeFromString<PtSearchResponse>(body) }
    }

    suspend fun startDownload(request: PtDownloadRequest): Outcome<PtDownloadJob> =
        executeJson(
            config = store.current(),
            pathSegments = listOf("api", "v1", "download"),
            method = "POST",
            bodyJson = json.encodeToString(request),
        ) { body -> json.decodeFromString<PtDownloadJob>(body) }

    suspend fun listJobs(): Outcome<List<PtDownloadJob>> =
        executeJson(
            config = store.current(),
            pathSegments = listOf("api", "v1", "jobs"),
            method = "GET",
        ) { body -> json.decodeFromString<List<PtDownloadJob>>(body) }

    suspend fun deleteJob(jobId: String): Outcome<Unit> =
        executeJson(
            config = store.current(),
            pathSegments = listOf("api", "v1", "jobs", jobId),
            method = "DELETE",
        ) { Unit }

    private suspend fun <T> executeJson(
        config: BridgeConfig,
        pathSegments: List<String>,
        queryParams: Map<String, String> = emptyMap(),
        method: String,
        bodyJson: String? = null,
        decode: (String) -> T,
    ): Outcome<T> = withContext(Dispatchers.IO) {
        val base = config.baseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return@withContext Outcome.Failure(
                IllegalArgumentException("invalid bridge url"),
                "fnOS Bridge 地址无效，请检查 http(s):// 地址",
            )
        if ((base.scheme != "http" && base.scheme != "https") ||
            base.username.isNotEmpty() || base.password.isNotEmpty()
        ) {
            return@withContext Outcome.Failure(
                IllegalArgumentException("invalid bridge origin"),
                "fnOS Bridge 地址必须是无内嵌凭据的 http(s):// 地址",
            )
        }
        val trimmedKey = config.apiKey.trim()
        if (trimmedKey.isBlank()) {
            return@withContext Outcome.Failure(
                IllegalStateException("missing bridge key"),
                "未填写 Bridge API Key",
            )
        }

        val urlBuilder = base.newBuilder()
        pathSegments.forEach { urlBuilder.addPathSegment(it) }
        queryParams.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        val initialUrl = urlBuilder.build()

        outcome {
            executeWithSameHostRedirects(
                originUrl = initialUrl,
                apiKey = trimmedKey,
                method = method,
                bodyJson = bodyJson,
            ).use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = runCatching { json.decodeFromString<BridgeErrorBody>(raw).detail }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                    val msg = detail ?: "HTTP ${resp.code}"
                    when (resp.code) {
                        401, 403 -> throw IllegalStateException("Bridge 认证失败：$msg")
                        503 -> throw IOException(detail ?: "PT 站点凭据未配置或服务暂不可用 (HTTP 503)")
                        else -> throw IOException("Bridge 请求失败：$msg")
                    }
                }
                decode(raw)
            }
        }
    }

    private fun executeWithSameHostRedirects(
        originUrl: HttpUrl,
        apiKey: String,
        method: String,
        bodyJson: String?,
    ): Response {
        var currentUrl = originUrl
        var currentMethod = method
        var currentBody = bodyJson

        for (hop in 0..MAX_REDIRECT_HOPS) {
            val req = buildRequest(currentUrl, apiKey, currentMethod, currentBody)
            val resp = bridgeHttp.newCall(req).execute()
            if (resp.code !in REDIRECT_CODES) {
                return resp
            }
            val location = resp.header("Location")
            val code = resp.code
            resp.close()

            if (hop == MAX_REDIRECT_HOPS) {
                throw IOException("Bridge 重定向次数过多")
            }
            if (location.isNullOrBlank()) {
                throw IOException("Bridge 返回无效重定向 (HTTP $code)")
            }
            val nextUrl = currentUrl.resolve(location)
                ?: throw IOException("Bridge 返回无法解析的重定向地址")
            if (!isAllowedRedirect(originUrl, nextUrl)) {
                throw IOException("已拒绝跨主机或不安全重定向")
            }
            currentUrl = nextUrl
            if (code == 303 && currentMethod != "GET" && currentMethod != "HEAD") {
                currentMethod = "GET"
                currentBody = null
            }
        }
        throw IOException("Bridge 重定向次数过多")
    }

    private fun buildRequest(
        url: HttpUrl,
        apiKey: String,
        method: String,
        bodyJson: String?,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("X-Bridge-Key", apiKey)
            .header("Accept", "application/json")
        return when (method) {
            "POST" -> builder.post((bodyJson ?: "{}").toRequestBody(jsonMediaType)).build()
            "DELETE" -> builder.delete().build()
            else -> builder.get().build()
        }
    }

    companion object {
        private const val MAX_REDIRECT_HOPS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        internal fun isAllowedRedirect(origin: HttpUrl, target: HttpUrl): Boolean {
            if (target.scheme != "http" && target.scheme != "https") return false
            if (origin.isHttps && !target.isHttps) return false
            if (target.username.isNotEmpty() || target.password.isNotEmpty()) return false
            return origin.host.equals(target.host, ignoreCase = true) && origin.port == target.port
        }
    }
}
