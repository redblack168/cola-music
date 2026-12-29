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
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import javax.net.ssl.SSLException

/**
 * HTTP client for the user's optional self-hosted fnOS Bridge service.
 *
 * Security hardening:
 * - Strips HTTP logging interceptors so `X-Bridge-Key`, URLs, and raw torrent bytes are never logged.
 * - Disables automatic redirects; GET allows up to 3 same-host non-downgrading redirects, while
 *   ALL write requests (`POST`/`DELETE`) reject ANY redirect and disable `retryOnConnectionFailure`
 *   so writes are never blindly retried or redirected.
 * - Never includes the API key or torrent contents in log output or exception messages.
 */
@Singleton
class BridgeClient @Inject constructor(
    @Named("plain") private val http: OkHttpClient,
    private val json: Json,
    private val store: BridgeConfigStore,
) {
    private val readBridgeHttp: OkHttpClient = http.newBuilder()
        .apply {
            interceptors().removeAll { it is HttpLoggingInterceptor }
            networkInterceptors().removeAll { it is HttpLoggingInterceptor }
        }
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val writeBridgeHttp: OkHttpClient = readBridgeHttp.newBuilder()
        .retryOnConnectionFailure(false)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val torrentMediaType = "application/x-bittorrent".toMediaType()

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

    /**
     * Imports a user-confirmed local `.torrent` file (raw `application/x-bittorrent` bytes, <= 4 MiB)
     * to fnOS via `POST /api/v1/cola/import` with `X-Cola-Confirm: 1`.
     * Rejects redirects, never blindly retries, accepts HTTP 200 or 202 only.
     */
    suspend fun importTorrent(torrentBytes: ByteArray): Outcome<ColaJob> {
        if (torrentBytes.isEmpty()) {
            return Outcome.Failure(IllegalArgumentException("empty torrent"), "所选种子文件为空")
        }
        if (torrentBytes.size > TorrentFileReader.MAX_TORRENT_BYTES) {
            return Outcome.Failure(
                IllegalArgumentException("torrent exceeds limit"),
                "种子文件超过 4 MiB 上限，已取消导入",
            )
        }
        return executeRequest(
            config = store.current(),
            pathSegments = listOf("api", "v1", "cola", "import"),
            method = "POST",
            extraHeaders = mapOf(HEADER_CONFIRM to "1"),
            body = torrentBytes.toRequestBody(torrentMediaType),
            acceptedCodes = ACCEPTED_WRITE_CODES,
        ) { body -> json.decodeFromString<ColaJob>(body) }
    }

    /**
     * Submits a user-confirmed PT result selection by opaque `selection_id` to
     * `POST /api/v1/cola/select` with `X-Cola-Confirm: 1`.
     * Preserves exact `{"selection_id":"..."}` body for all normal submissions.
     * Rejects redirects, never blindly retries, accepts HTTP 200 or 202 only.
     */
    suspend fun selectDownload(selectionId: String): Outcome<ColaJob> {
        val trimmed = selectionId.trim()
        if (trimmed.isEmpty()) {
            return Outcome.Failure(IllegalArgumentException("blank selection_id"), "该条目不支持直接选择下载")
        }
        val payload = json.encodeToString(ColaSelectRequest(selectionId = trimmed))
        return executeRequest(
            config = store.current(),
            pathSegments = listOf("api", "v1", "cola", "select"),
            method = "POST",
            extraHeaders = mapOf(HEADER_CONFIRM to "1"),
            body = payload.toRequestBody(jsonMediaType),
            acceptedCodes = ACCEPTED_WRITE_CODES,
        ) { body -> json.decodeFromString<ColaJob>(body) }
    }

    /**
     * Submits a user-confirmed eligible DIC Music selection with explicit freeleech coupon opt-in:
     * sends exact `{"selection_id":"...","use_coupon":true}` to `POST /api/v1/cola/select`
     * with `X-Cola-Confirm: 1`. No retries, no redirects, no silent fallback to regular download.
     */
    suspend fun selectDownloadWithCoupon(selectionId: String): Outcome<ColaJob> {
        val trimmed = selectionId.trim()
        if (trimmed.isEmpty()) {
            return Outcome.Failure(IllegalArgumentException("blank selection_id"), "该条目不支持直接选择下载")
        }
        val payload = json.encodeToString(ColaSelectCouponRequest(selectionId = trimmed, useCoupon = true))
        return executeRequest(
            config = store.current(),
            pathSegments = listOf("api", "v1", "cola", "select"),
            method = "POST",
            extraHeaders = mapOf(HEADER_CONFIRM to "1"),
            body = payload.toRequestBody(jsonMediaType),
            acceptedCodes = ACCEPTED_WRITE_CODES,
        ) { body -> json.decodeFromString<ColaJob>(body) }
    }

    /** Lists active & recent fnOS Cola download/indexing jobs via `GET /api/v1/cola/jobs`. */
    suspend fun listColaJobs(): Outcome<List<ColaJob>> =
        executeJson(
            config = store.current(),
            pathSegments = listOf("api", "v1", "cola", "jobs"),
            method = "GET",
        ) { body -> json.decodeFromString<List<ColaJob>>(body) }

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
    ): Outcome<T> = executeRequest(
        config = config,
        pathSegments = pathSegments,
        queryParams = queryParams,
        method = method,
        body = if (method == "POST") (bodyJson ?: "{}").toRequestBody(jsonMediaType) else null,
        decode = decode,
    )

    private suspend fun <T> executeRequest(
        config: BridgeConfig,
        pathSegments: List<String>,
        queryParams: Map<String, String> = emptyMap(),
        method: String,
        extraHeaders: Map<String, String> = emptyMap(),
        body: RequestBody? = null,
        acceptedCodes: Set<Int>? = null,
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
        val isWrite = method != "GET" && method != "HEAD"

        val res = outcome {
            executeWithRedirectPolicy(
                originUrl = initialUrl,
                apiKey = trimmedKey,
                method = method,
                extraHeaders = extraHeaders,
                body = body,
                allowSameHostRedirects = !isWrite,
            ).use { resp ->
                val raw = resp.body?.string().orEmpty()
                val ok = if (acceptedCodes != null) resp.code in acceptedCodes else resp.isSuccessful
                if (!ok) {
                    val detail = runCatching { json.decodeFromString<BridgeErrorBody>(raw).detail }
                        .getOrNull()
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                    when (resp.code) {
                        401, 403 -> throw IllegalStateException(formatBridgeError(resp.code, detail))
                        else -> throw IOException(formatBridgeError(resp.code, detail))
                    }
                }
                decode(raw)
            }
        }
        when (res) {
            is Outcome.Success -> res
            is Outcome.Failure -> Outcome.Failure(res.error, formatNetworkFailure(res.error, res.message))
        }
    }

    private fun executeWithRedirectPolicy(
        originUrl: HttpUrl,
        apiKey: String,
        method: String,
        extraHeaders: Map<String, String>,
        body: RequestBody?,
        allowSameHostRedirects: Boolean,
    ): Response {
        val client = if (allowSameHostRedirects) readBridgeHttp else writeBridgeHttp
        var currentUrl = originUrl
        var currentMethod = method
        var currentBody = body

        val maxHops = if (allowSameHostRedirects) MAX_REDIRECT_HOPS else 0
        for (hop in 0..maxHops) {
            val req = buildRequest(currentUrl, apiKey, currentMethod, extraHeaders, currentBody)
            val resp = client.newCall(req).execute()
            if (resp.code !in REDIRECT_CODES) {
                return resp
            }
            val location = resp.header("Location")
            val code = resp.code
            resp.close()

            if (!allowSameHostRedirects) {
                throw IOException("写操作已拒绝重定向 (HTTP $code)")
            }
            if (hop == maxHops) {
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
        extraHeaders: Map<String, String>,
        body: RequestBody?,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("X-Bridge-Key", apiKey)
            .header("Accept", "application/json")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        return when (method) {
            "POST" -> builder.post(body ?: "{}".toRequestBody(jsonMediaType)).build()
            "DELETE" -> builder.delete().build()
            else -> builder.get().build()
        }
    }

    companion object {
        internal const val HEADER_CONFIRM = "X-Cola-Confirm"
        private const val MAX_REDIRECT_HOPS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ACCEPTED_WRITE_CODES = setOf(200, 202)

        internal fun formatNetworkFailure(error: Throwable, existingMessage: String?): String = when (error) {
            is SocketTimeoutException -> "请求超时，请检查网络连接后重试"
            is UnknownHostException -> "无法解析服务地址，请检查网络或服务配置"
            is ConnectException -> "无法连接到服务，请确认服务正在运行"
            is SSLException -> "HTTPS 安全连接失败，请检查服务地址或证书"
            else -> existingMessage?.takeIf { it.isNotBlank() } ?: error.message?.takeIf { it.isNotBlank() } ?: "网络请求失败"
        }

        internal fun formatBridgeError(code: Int, detail: String?): String {
            val clean = detail?.trim()?.takeIf { it.isNotEmpty() }
            if (clean != null) {
                val trimmed = if (clean.length > 140) clean.take(140) + "…" else clean
                return when (code) {
                    401, 403 -> if (trimmed.contains("认证") || trimmed.contains("auth", ignoreCase = true)) {
                        trimmed
                    } else {
                        "认证失败：$trimmed"
                    }
                    else -> trimmed
                }
            }
            return when (code) {
                401, 403 -> "连接认证失败 (HTTP $code)"
                404, 405 -> "当前服务端版本暂不支持该接口 (HTTP $code)"
                408 -> "请求超时，请稍后重试 (HTTP 408)"
                409 -> "选项冲突或令牌不可用 (HTTP 409)"
                410 -> "选项已过期，请重新搜索 (HTTP 410)"
                429 -> "请求过于频繁，请稍后重试 (HTTP 429)"
                500, 502, 504 -> "服务端暂时异常，请稍后重试 (HTTP $code)"
                503 -> "服务暂不可用 (HTTP 503)"
                else -> "请求失败 (HTTP $code)"
            }
        }

        internal fun isAllowedRedirect(origin: HttpUrl, target: HttpUrl): Boolean {
            if (target.scheme != "http" && target.scheme != "https") return false
            if (origin.isHttps && !target.isHttps) return false
            if (target.username.isNotEmpty() || target.password.isNotEmpty()) return false
            return origin.host.equals(target.host, ignoreCase = true) && origin.port == target.port
        }
    }
}
