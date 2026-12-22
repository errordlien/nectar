package app.nectar.core.matrix.honeycomb

/**
 * Fills a bridge's cookie step from what a web sign-in left behind: cookies
 * per domain, the page's localStorage and headers the page sent. Platform
 * code (an Android WebView, or text pasted on Windows) gathers the raw
 * values; this decides which field each one fills.
 */
class CookieCollector(private val fields: List<CookieField>) {

    private val cookies = mutableMapOf<String, String>()
    private val storage = mutableMapOf<String, String>()
    private val headers = mutableMapOf<String, String>()

    /** Cookies as a `Cookie:` header value (`a=1; b=2`), as Android's CookieManager returns them. */
    fun addCookieHeader(header: String?) {
        header?.split(';')?.forEach { part ->
            val i = part.indexOf('=')
            if (i > 0) cookies[part.substring(0, i).trim()] = part.substring(i + 1).trim()
        }
    }

    fun addLocalStorage(key: String, value: String) {
        storage[key] = value
    }

    /** A request the page made: only headers from URLs a source asks for are kept. */
    fun addRequest(url: String, requestHeaders: Map<String, String>) {
        for (f in fields) for (s in f.sources) {
            if (s.type != "request_header") continue
            val re = s.requestUrlRegex
            if (re != null && !Regex(re).containsMatchIn(url)) continue
            requestHeaders.entries.firstOrNull { it.key.equals(s.name, ignoreCase = true) }?.let { headers[s.name.lowercase()] = it.value }
        }
    }

    /** Domains to read cookies for: the step's URL plus every source's cookie_domain. */
    fun cookieUrls(stepUrl: String): List<String> =
        (listOf(stepUrl) + fields.flatMap { f -> f.sources.mapNotNull { it.cookieDomain } }.map { "https://" + it.trimStart('.') + "/" })
            .distinct()

    /** localStorage keys the page should be asked for. */
    val storageKeys: List<String>
        get() = fields.flatMap { f -> f.sources.filter { it.type == "local_storage" }.map { it.name } }.distinct()

    fun values(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (f in fields) {
            for (s in f.sources) {
                val v = when (s.type) {
                    "cookie" -> cookies[s.name]
                    "local_storage" -> storage[s.name]
                    "request_header" -> headers[s.name.lowercase()]
                    else -> null
                }
                if (!v.isNullOrEmpty()) {
                    out[f.id] = v
                    break
                }
            }
        }
        return out
    }

    /** Required fields still without a value. */
    fun missing(): List<CookieField> {
        val have = values()
        return fields.filter { it.required && it.id !in have }
    }

    val complete get() = missing().isEmpty()

    companion object {
        /**
         * Pulls cookies and headers out of something pasted: a "Copy as
         * cURL" command, a raw Cookie header, or name=value pairs. The same
         * rules as Honeycomb's own page.
         */
        fun fromPasted(fields: List<CookieField>, text: String): CookieCollector {
            val c = CookieCollector(fields)
            val headerValues = mutableMapOf<String, String>()
            val flag = Regex("""(?:-H|--header|-b|--cookie)\s+(?:\$?'((?:[^'\\]|\\.)*)'|"((?:[^"\\]|\\.)*)")""")
            var sawFlag = false
            for (m in flag.findAll(text)) {
                sawFlag = true
                val raw = m.groupValues[1].ifEmpty { m.groupValues[2] }
                val v = raw.replace(Regex("""\\(.)"""), "$1")
                val isCookieFlag = m.value.startsWith("-b") || m.value.startsWith("--cookie")
                val colon = v.indexOf(':')
                when {
                    isCookieFlag -> c.addCookieHeader(v)
                    colon > 0 -> {
                        val name = v.substring(0, colon).trim().lowercase()
                        val value = v.substring(colon + 1).trim()
                        if (name == "cookie") c.addCookieHeader(value) else headerValues[name] = value
                    }
                }
            }
            if (!sawFlag) {
                for (line in text.lines()) {
                    val colon = line.indexOf(':')
                    val name = if (colon > 0) line.substring(0, colon).trim() else ""
                    if (colon > 0 && name.matches(Regex("[A-Za-z-]+"))) {
                        if (name.equals("cookie", ignoreCase = true)) c.addCookieHeader(line.substring(colon + 1))
                        else headerValues[name.lowercase()] = line.substring(colon + 1).trim()
                    } else if ('=' in line) {
                        c.addCookieHeader(line)
                    }
                }
            }
            c.headers.putAll(headerValues)
            return c
        }
    }
}
