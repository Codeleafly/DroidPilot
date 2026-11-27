package dev.droidpilot.app.security

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class ParsedConnectUrl(
    val wsEndpointUrl: String,
    val pairingCode: String?,
    val isInsecureWs: Boolean,
    val host: String,
)

object HmacAuth {
    /**
     * Parses a smart connection URL (e.g. wss://pilot.example.com?code=K9M4-P2X7),
     * strips `code` from the HTTP upgrade URL so the pairing secret is never sent over HTTP,
     * and normalizes path to `/ws` if empty or `/`.
     */
    fun parseSmartUrl(rawUrl: String): ParsedConnectUrl {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "Connection URL is empty." }

        val uri = URI(trimmed)
        val scheme = uri.scheme?.lowercase()
        require(scheme == "ws" || scheme == "wss") {
            "URL must start with ws:// or wss://"
        }
        val host = uri.host
        require(!host.isNullOrBlank()) { "Connection URL missing valid host." }

        var pairingCode: String? = null
        val keptParams = mutableListOf<String>()
        val rawQuery = uri.rawQuery
        if (!rawQuery.isNullOrEmpty()) {
            for (pair in rawQuery.split("&")) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val key = URLDecoder.decode(if (eq >= 0) pair.substring(0, eq) else pair, "UTF-8")
                val value = if (eq >= 0) URLDecoder.decode(pair.substring(eq + 1), "UTF-8") else ""
                if (key == "code") {
                    pairingCode = value
                } else {
                    keptParams.add(
                        "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}",
                    )
                }
            }
        }

        val normalizedPath = when {
            uri.path.isNullOrEmpty() || uri.path == "/" -> "/ws"
            else -> uri.path
        }
        val portSegment = if (uri.port > 0) ":${uri.port}" else ""
        val querySegment = if (keptParams.isNotEmpty()) "?${keptParams.joinToString("&")}" else ""
        val endpoint = "$scheme://$host$portSegment$normalizedPath$querySegment"

        return ParsedConnectUrl(
            wsEndpointUrl = endpoint,
            pairingCode = pairingCode?.takeIf { it.isNotBlank() },
            isInsecureWs = scheme == "ws",
            host = host,
        )
    }

    fun sha256Hex(input: String): String = sha256Hex(input.toByteArray(Charsets.UTF_8))

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.toHexStringLower()
    }

    fun hmacSha256Hex(secret: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).toHexStringLower()
    }

    fun signChallenge(secret: String, nonce: String, deviceId: String, serverTs: Long): String {
        return hmacSha256Hex(secret, "$nonce:$deviceId:$serverTs")
    }

    fun deriveSessionSecret(sessionToken: String): String = sha256Hex(sessionToken)

    private fun ByteArray.toHexStringLower(): String {
        val chars = CharArray(size * 2)
        val hex = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }
}
