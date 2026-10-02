package com.tanisman.tracker.ml

import java.io.BufferedInputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fetches a page for enrichment.
 *
 * This is the app's only outbound request, and the URL comes from whatever the
 * user shared, so it is treated as hostile:
 *
 * * HTTPS only — cleartext is disabled at the manifest level too.
 * * Private, loopback and link-local addresses are refused, so a shared link
 *   cannot be used to probe the phone's own network.
 * * At most three redirects, each re-checked against the same rules.
 * * A response size cap and a timeout, so a slow or endless body cannot hold
 *   the worker open.
 */
@Singleton
class PageFetcher @Inject constructor() {

    sealed interface Result {
        data class Ok(val title: String?, val description: String?, val text: String) : Result
        data class Failed(val reason: Reason) : Result
    }

    enum class Reason {
        NOT_HTTPS,
        BLOCKED_ADDRESS,
        UNRESOLVABLE,
        TOO_MANY_REDIRECTS,
        /** A 4xx. The page will answer the same way next time. */
        HTTP_ERROR,
        /** A 5xx. The server is having a moment; another attempt may work. */
        SERVER_ERROR,
        NOT_HTML,
        TIMEOUT,
        LOGIN_WALL,
        NETWORK,
        ;

        /**
         * Whether trying again could plausibly succeed.
         *
         * Retrying a login wall or a 404 three times is three times the delay
         * for the same answer; retrying a timeout is how a flaky connection
         * stops costing the user a summary.
         */
        val transient: Boolean
            get() = this == TIMEOUT || this == NETWORK || this == SERVER_ERROR ||
                this == UNRESOLVABLE
    }

    suspend fun fetch(rawUrl: String): Result = withContext(Dispatchers.IO) {
        var url = try {
            URL(rawUrl)
        } catch (e: Exception) {
            return@withContext Result.Failed(Reason.NOT_HTTPS)
        }

        var redirects = 0
        while (true) {
            if (!url.protocol.equals("https", ignoreCase = true)) {
                return@withContext Result.Failed(Reason.NOT_HTTPS)
            }
            if (!isPublicHost(url.host)) {
                return@withContext Result.Failed(
                    if (resolvedOrNull(url.host) == null) Reason.UNRESOLVABLE else Reason.BLOCKED_ADDRESS,
                )
            }

            val connection = try {
                (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml")
                    setRequestProperty("Accept-Language", "tr,en;q=0.8")
                }
            } catch (e: Exception) {
                return@withContext Result.Failed(Reason.NETWORK)
            }

            try {
                val code = connection.responseCode
                when {
                    code in 300..399 -> {
                        val location = connection.getHeaderField("Location")
                            ?: return@withContext Result.Failed(Reason.HTTP_ERROR)
                        redirects++
                        if (redirects > MAX_REDIRECTS) {
                            return@withContext Result.Failed(Reason.TOO_MANY_REDIRECTS)
                        }
                        url = try {
                            URL(url, location)
                        } catch (e: Exception) {
                            return@withContext Result.Failed(Reason.HTTP_ERROR)
                        }
                        continue
                    }

                    code == 401 || code == 403 -> return@withContext Result.Failed(Reason.LOGIN_WALL)
                    code >= 500 -> return@withContext Result.Failed(Reason.SERVER_ERROR)
                    code !in 200..299 -> return@withContext Result.Failed(Reason.HTTP_ERROR)
                }

                val contentType = connection.contentType.orEmpty().lowercase()
                if (contentType.isNotEmpty() && !contentType.contains("html") && !contentType.contains("text")) {
                    return@withContext Result.Failed(Reason.NOT_HTML)
                }

                val html = BufferedInputStream(connection.inputStream).use { stream ->
                    val buffer = ByteArray(8 * 1024)
                    val out = StringBuilder()
                    var total = 0
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_BYTES) break
                        out.append(String(buffer, 0, read, Charsets.UTF_8))
                    }
                    out.toString()
                }

                return@withContext HtmlExtractor.extract(html)
            } catch (e: java.net.SocketTimeoutException) {
                return@withContext Result.Failed(Reason.TIMEOUT)
            } catch (e: Exception) {
                return@withContext Result.Failed(Reason.NETWORK)
            } finally {
                connection.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        Result.Failed(Reason.NETWORK)
    }

    private fun resolvedOrNull(host: String): Array<InetAddress>? = try {
        InetAddress.getAllByName(host)
    } catch (e: UnknownHostException) {
        null
    }

    /**
     * Every address the host resolves to must be public. Checking only the
     * first would leave a DNS entry with one public and one private answer as a
     * way in.
     */
    private fun isPublicHost(host: String): Boolean {
        val addresses = resolvedOrNull(host) ?: return false
        if (addresses.isEmpty()) return false
        return addresses.all { isPublicAddress(it) }
    }

    private fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress) return false
        if (address.isLinkLocalAddress || address.isSiteLocalAddress) return false
        if (address.isMulticastAddress) return false
        when (address) {
            is Inet4Address -> {
                val b = address.address.map { it.toInt() and 0xFF }
                // Carrier-grade NAT and the cloud metadata address, neither of
                // which java.net classifies as site-local.
                if (b[0] == 100 && b[1] in 64..127) return false
                if (b[0] == 169 && b[1] == 254) return false
                if (b[0] == 0) return false
            }
            is Inet6Address -> {
                val first = address.address[0].toInt() and 0xFF
                // fc00::/7, unique local addresses.
                if (first and 0xFE == 0xFC) return false
            }
        }
        return true
    }

    private companion object {
        const val MAX_REDIRECTS = 3
        const val MAX_BYTES = 512 * 1024
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 10_000
        const val USER_AGENT = "PersonalTracker/1.0 (+local; enrichment)"
    }
}

/**
 * Pulls a title, a description and readable text out of raw HTML.
 *
 * Deliberately not a full parser: this input is untrusted, and the output is
 * only ever fed to a summariser as quoted data.
 */
object HtmlExtractor {
    private val SCRIPT_STYLE = Regex(
        "<(script|style|noscript|template)\\b[^>]*>.*?</\\1>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val TAG = Regex("<[^>]+>")
    private val TITLE = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val META_DESC = Regex(
        "<meta[^>]+(?:name|property)\\s*=\\s*[\"'](?:description|og:description)[\"'][^>]*content\\s*=\\s*[\"']([^\"']*)[\"']",
        RegexOption.IGNORE_CASE,
    )
    private val META_DESC_REVERSED = Regex(
        "<meta[^>]+content\\s*=\\s*[\"']([^\"']*)[\"'][^>]*(?:name|property)\\s*=\\s*[\"'](?:description|og:description)[\"']",
        RegexOption.IGNORE_CASE,
    )
    private val WHITESPACE = Regex("\\s+")

    /**
     * Reference and edit markers that reference works leave in the text.
     *
     * `[2]`, `[12]`, `[a]` are citation anchors and `[değiştir | kaynağı değiştir]`
     * is a section edit link. None of them are prose, and all of them land in
     * the middle of the first sentence a summary is built from.
     */
    private val CITATION_MARKERS = Regex(
        "\\[\\s*(\\d{1,3}|[a-z]|not \\d+|kaynak belirtilmeli|citation needed|" +
            "değiştir[^\\]]*|edit[^\\]]*)\\s*\\]",
        RegexOption.IGNORE_CASE,
    )
    private val LOGIN_MARKERS = listOf(
        "sign in to continue", "log in to continue", "please log in", "giriş yapın",
        "oturum açın", "create an account to", "subscribe to read",
    )

    fun extract(html: String): PageFetcher.Result {
        val stripped = SCRIPT_STYLE.replace(html, " ")
        val title = TITLE.find(html)?.groupValues?.get(1)?.let { decodeEntities(it).trim() }
        val description = (META_DESC.find(html) ?: META_DESC_REVERSED.find(html))
            ?.groupValues?.get(1)
            ?.let { decodeEntities(it).trim() }
        val decoded = decodeEntities(TAG.replace(stripped, " "))
        val text = WHITESPACE.replace(CITATION_MARKERS.replace(decoded, " "), " ").trim()

        val lowered = text.lowercase()
        if (text.length < 200 && LOGIN_MARKERS.any { lowered.contains(it) }) {
            return PageFetcher.Result.Failed(PageFetcher.Reason.LOGIN_WALL)
        }
        return PageFetcher.Result.Ok(
            title = title?.takeIf { it.isNotBlank() },
            description = description?.takeIf { it.isNotBlank() },
            text = text.take(MAX_TEXT),
        )
    }

    /**
     * Decode HTML entities.
     *
     * Hexadecimal numeric entities matter more than decimal ones here: Turkish
     * pages routinely write `&#x15f;` for `ş` and `&#x11f;` for `ğ`, and a
     * decoder that only understands `&#351;` leaves the summary reading
     * "Mesajla&#x15f;mada" — which is worse than no summary, because it looks
     * like the page was read correctly.
     */
    private fun decodeEntities(s: String): String {
        if (!s.contains('&')) return s
        var out = s
        NAMED.forEach { (entity, replacement) -> out = out.replace(entity, replacement) }
        return NUMERIC.replace(out) { m ->
            val hex = m.groupValues[1].isNotEmpty()
            val digits = m.groupValues[2]
            val code = if (hex) digits.toIntOrNull(16) else digits.toIntOrNull()
            // Control characters and anything outside Unicode are dropped rather
            // than rendered, so a hostile page cannot inject a bidi override or
            // a zero-width joiner into a summary.
            code?.takeIf { it in 32..0x10FFFF && it !in 0x202A..0x202E && it != 0xFEFF }
                ?.let { runCatching { String(Character.toChars(it)) }.getOrNull() }
                ?: ""
        }
    }

    private val NUMERIC = Regex("&#(x|X)?([0-9a-fA-F]{1,6});")

    private val NAMED = listOf(
        "&nbsp;" to " ",
        "&lt;" to "<",
        "&gt;" to ">",
        "&quot;" to "\"",
        "&apos;" to "'",
        "&hellip;" to "…",
        "&mdash;" to "—",
        "&ndash;" to "–",
        "&lsquo;" to "\u2018",
        "&rsquo;" to "\u2019",
        "&ldquo;" to "\u201C",
        "&rdquo;" to "\u201D",
        "&laquo;" to "«",
        "&raquo;" to "»",
        "&deg;" to "°",
        "&euro;" to "€",
        "&pound;" to "£",
        "&trade;" to "™",
        "&copy;" to "©",
        "&reg;" to "®",
        "&middot;" to "·",
        "&bull;" to "•",
        "&shy;" to "",
        "&zwnj;" to "",
        "&zwj;" to "",
        // Last, so a literal "&amp;lt;" decodes to "&lt;" and not to "<".
        "&amp;" to "&",
    )

    private const val MAX_TEXT = 20_000
}
