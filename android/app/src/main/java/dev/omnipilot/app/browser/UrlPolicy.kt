package dev.omnipilot.app.browser

import java.net.URI

/**
 * Strict URL scheme policy for OmniPilot's Android WebView and URL handlers.
 * Allows only http:// and https:// URLs with a non-empty host.
 */
object UrlPolicy {
    private val ALLOWED_SCHEMES = setOf("http", "https")
    private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")

    private fun containsControlOrWhitespace(value: String): Boolean {
        return value.any { ch -> ch.code < 0x20 || ch.code == 0x7F || ch.isWhitespace() }
    }

    fun isAllowedHttpUrl(rawUrl: String?): Boolean {
        return runCatching { requireAllowedHttpUrl(rawUrl) }.isSuccess
    }

    fun isAllowedWebViewNavigation(rawUrl: String?, isForMainFrame: Boolean): Boolean {
        if (!isForMainFrame && rawUrl?.trim().equals("about:blank", ignoreCase = true)) {
            return true
        }
        return isAllowedHttpUrl(rawUrl)
    }

    fun requireAllowedHttpUrl(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        require(trimmed.isNotEmpty()) { "URL must be a non-empty string." }
        require(!containsControlOrWhitespace(trimmed)) {
            "URL '$rawUrl' contains invalid whitespace or control characters."
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid URL '$rawUrl'.")
        val scheme = uri.scheme?.lowercase()
            ?: throw IllegalArgumentException("Invalid URL '$rawUrl'. Include http:// or https://.")
        require(scheme in ALLOWED_SCHEMES) {
            "Blocked URL scheme '$scheme:'. Only http:// and https:// URLs are allowed."
        }
        require(!uri.isOpaque && !uri.host.isNullOrBlank()) {
            "URL '$rawUrl' must include a valid host."
        }
        require(uri.port == -1 || uri.port in 1..65535) {
            "URL '$rawUrl' contains an invalid port."
        }
        return trimmed
    }

    /**
     * Normalizes user-entered text in the in-app Browser URL bar.
     * Explicit schemes other than http/https (e.g., file:, content:, intent:, javascript:, data:)
     * are strictly rejected; scheme-less host inputs default to https://.
     */
    fun normalizeUserUrlInput(rawInput: String): String {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "Enter a URL to load." }
        require(!containsControlOrWhitespace(trimmed)) {
            "URL contains invalid whitespace or control characters."
        }
        val candidate = if (SCHEME_PREFIX_REGEX.matches(trimmed)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return requireAllowedHttpUrl(candidate)
    }
}
