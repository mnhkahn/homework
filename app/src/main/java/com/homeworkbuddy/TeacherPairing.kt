package com.homeworkbuddy

import java.net.URI
import org.json.JSONObject

data class TeacherConnectionConfig(
    val deviceId: String,
    val deviceName: String,
    val websocketUrl: String,
    val token: String,
)

/** Only standalone Homework gateway v1 QR codes, credentials and polling responses are accepted. */
internal object TeacherPairing {
    const val SERVICE = "homework-gateway"
    const val PROTOCOL = 1
    const val DEFAULT_CONNECTION_URL = "https://homework.cyeam.com/tablet/v1/poll"
    private val KNOWN_LEGACY_URLS = setOf(
        DEFAULT_CONNECTION_URL,
        "https://mr-li-tablet-relay.vercel.app/tablet/v1/poll",
        "wss://homework.cyeam.com/tablet/v1/ws",
        "wss://mr-li-tablet-relay.vercel.app/tablet/v1/ws",
    )

    data class Request(val url: String, val code: String)

    fun isGateway(value: JSONObject): Boolean =
        value.optString("service") == SERVICE && value.optInt("protocol", -1) == PROTOCOL

    fun request(rawQr: String): Request {
        val qr = JSONObject(rawQr.trim())
        require(isGateway(qr)) { "请扫描独立 Homework 网关生成的配对二维码，旧版二维码已不再支持" }
        val url = qr.getString("pair_url").trim()
        endpoint(url, setOf("https"), "/tablet/v1/pair", "网关配对地址无效")
        val code = qr.getString("code").trim()
        require(code.isNotEmpty()) { "二维码缺少配对码" }
        return Request(url, code)
    }

    fun response(result: JSONObject): TeacherConnectionConfig {
        require(isGateway(result)) { "此服务端不是支持的独立 Homework 网关" }
        val device = result.getJSONObject("device")
        val connection = result.getJSONObject("connection")
        val rawUrl = connection.optString("poll_url").trim().ifEmpty { connection.optString("url").trim() }
        val url = normalizeConnectionUrl(rawUrl)
        val id = device.getString("id").trim()
        val name = device.getString("name").trim()
        val token = connection.getString("token").trim()
        require(id.isNotEmpty() && name.isNotEmpty() && token.isNotEmpty()) { "服务端未返回完整的设备凭证，请重新扫码" }
        return TeacherConnectionConfig(id, name, url, token)
    }

    fun normalizeConnectionUrl(url: String): String {
        val trimmed = url.trim()
        if (runCatching { endpoint(trimmed, setOf("https"), "/tablet/v1/poll", "网关连接地址无效") }.isSuccess) {
            return trimmed
        }
        endpoint(trimmed, setOf("wss"), "/tablet/v1/ws", "网关连接地址无效")
        val uri = URI(trimmed)
        return URI("https", uri.userInfo, uri.host, uri.port, "/tablet/v1/poll", null, null).toString()
    }

    fun isConnectionUrl(url: String): Boolean = runCatching {
        normalizeConnectionUrl(url)
    }.isSuccess

    fun endpointUrl(connectionUrl: String, path: String): String {
        val uri = URI(connectionUrl.trim())
        val scheme = when (uri.scheme?.lowercase()) {
            "https", "wss" -> "https"
            "http", "ws" -> "http"
            else -> throw IllegalArgumentException("网关连接地址无效")
        }
        require(!uri.host.isNullOrBlank()) { "网关连接地址无效" }
        return URI(scheme, uri.userInfo, uri.host, uri.port, path, null, null).toString()
    }

    /** Unmarked 0.7.0 bindings and legacy WSS URLs are retained and migrated to HTTPS polling. */
    fun canReuseStoredConnection(url: String, service: String?): Boolean =
        isConnectionUrl(url) && (service == SERVICE || (service == null && url.trim() in KNOWN_LEGACY_URLS))

    private fun endpoint(value: String, schemes: Set<String>, path: String, message: String) {
        val uri = runCatching { URI(value) }.getOrNull()
        require(uri != null && uri.scheme?.lowercase() in schemes && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.fragment == null && uri.query == null && uri.path == path) { message }
    }
}
