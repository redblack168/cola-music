package com.colamusic.core.network.bridge

import com.colamusic.core.common.Outcome
import com.colamusic.core.common.outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * HTTP client for the user's self-hosted fnOS `cola-bridge` container.
 * Uses the plain OkHttp stack so Subsonic/Emby/Plex auth interceptors never interfere.
 */
@Singleton
class BridgeClient @Inject constructor(
    @Named("plain") private val http: OkHttpClient,
    private val json: Json,
    private val store: BridgeConfigStore,
) {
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
                IllegalArgumentException("fnOS Bridge 地址无效，请检查 http(s):// 地址"),
                "fnOS Bridge 地址无效，请检查 http(s):// 地址",
            )
        if (config.apiKey.isBlank()) {
            return@withContext Outcome.Failure(
                IllegalStateException("未填写 Bridge API Key"),
                "未填写 Bridge API Key",
            )
        }

        val urlBuilder = base.newBuilder()
        pathSegments.forEach { urlBuilder.addPathSegment(it) }
        queryParams.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }

        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("X-Bridge-Key", config.apiKey.trim())
            .header("Accept", "application/json")

        when (method) {
            "POST" -> reqBuilder.post((bodyJson ?: "{}").toRequestBody(jsonMediaType))
            "DELETE" -> reqBuilder.delete()
            else -> reqBuilder.get()
        }

        outcome {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = runCatching { json.decodeFromString<BridgeErrorBody>(raw).detail }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                    val msg = detail ?: "HTTP ${resp.code}"
                    when (resp.code) {
                        401, 403 -> throw IllegalStateException("Bridge 认证失败：$msg")
                        else -> throw java.io.IOException("Bridge 请求失败：$msg")
                    }
                }
                decode(raw)
            }
        }
    }
}
