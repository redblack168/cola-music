package com.colamusic.core.network.bridge

import com.colamusic.core.common.Outcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream

@Serializable
internal data class BridgePairingPayload(
    val baseUrl: String? = null,
    val apiKey: String? = null,
)

data class ParsedBridgePairing(
    val baseUrl: String,
    val apiKey: String,
    val displayHost: String,
)

/**
 * Validates and parses a small private Bridge pairing JSON file:
 *   `{"baseUrl":"http://host:port","apiKey":"..."}`
 *
 * Security invariants:
 * - Enforces a strict byte-size cap ([MAX_BYTES]) before decoding.
 * - Requires a valid `http://` or `https://` origin with NO embedded credentials, query, or fragment.
 * - Requires a non-empty API key with no control characters.
 * - Never echoes or logs the API key in error messages.
 */
object BridgePairingParser {
    const val MAX_BYTES = 4096
    private const val MAX_API_KEY_LENGTH = 512

    /**
     * Reads up to [maxBytes] from [input]. Returns `null` if the stream exceeds [maxBytes]
     * so oversized files are rejected without loading them into memory.
     */
    fun readBoundedBytes(input: InputStream, maxBytes: Int = MAX_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun parse(bytes: ByteArray, json: Json): Outcome<ParsedBridgePairing> {
        if (bytes.isEmpty()) {
            return Outcome.Failure(IllegalArgumentException("empty"), "配置文件为空")
        }
        if (bytes.size > MAX_BYTES) {
            return Outcome.Failure(IllegalArgumentException("too large"), "配置文件超过大小限制（最大 ${MAX_BYTES} 字节）")
        }

        val text = bytes.toString(Charsets.UTF_8).trim()
        val payload = runCatching { json.decodeFromString<BridgePairingPayload>(text) }
            .getOrElse {
                return Outcome.Failure(IllegalArgumentException("invalid json"), "JSON 格式无效，需要包含 baseUrl 和 apiKey")
            }

        val rawUrl = payload.baseUrl?.trim().orEmpty()
        val parsedUrl = rawUrl.toHttpUrlOrNull()
            ?: return Outcome.Failure(IllegalArgumentException("invalid url"), "baseUrl 必须是有效的 http:// 或 https:// 地址")

        if (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") {
            return Outcome.Failure(IllegalArgumentException("invalid scheme"), "仅支持 http:// 或 https:// 协议")
        }
        if (parsedUrl.username.isNotEmpty() || parsedUrl.password.isNotEmpty()) {
            return Outcome.Failure(IllegalArgumentException("credentials in url"), "baseUrl 不允许包含内嵌账号或密码")
        }
        if (parsedUrl.query != null || parsedUrl.fragment != null) {
            return Outcome.Failure(IllegalArgumentException("query or fragment"), "baseUrl 应仅包含服务地址（不含查询参数或片段）")
        }
        if (parsedUrl.host.isBlank()) {
            return Outcome.Failure(IllegalArgumentException("blank host"), "baseUrl 缺少有效主机名")
        }

        val key = payload.apiKey?.trim().orEmpty()
        if (key.isEmpty()) {
            return Outcome.Failure(IllegalArgumentException("blank apiKey"), "apiKey 不能为空")
        }
        if (key.length > MAX_API_KEY_LENGTH || key.any { it.code < 0x20 || it.code == 0x7F }) {
            return Outcome.Failure(IllegalArgumentException("invalid apiKey"), "apiKey 格式无效")
        }

        val normalizedUrl = rawUrl.trimEnd('/')
        val isDefaultPort = (parsedUrl.scheme == "http" && parsedUrl.port == 80) ||
            (parsedUrl.scheme == "https" && parsedUrl.port == 443)
        val displayHost = if (isDefaultPort) parsedUrl.host else "${parsedUrl.host}:${parsedUrl.port}"

        return Outcome.Success(
            ParsedBridgePairing(
                baseUrl = normalizedUrl,
                apiKey = key,
                displayHost = displayHost,
            )
        )
    }
}
