package town.aly.kirakira

import android.content.Context
import android.content.pm.PackageManager
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import org.json.JSONException
import org.json.JSONObject

/**
 * Manual, on-demand check against GitHub Releases for newer signed KiraKira APKs.
 * Never performs network traffic unless explicitly invoked by the user.
 */
object UpdateCheck {
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/alyraffauf/kirakira/releases/latest"
    const val APK_ASSET_NAME = "kirakira.apk"

    internal const val ACCEPT_HEADER = "application/vnd.github+json"
    internal const val API_VERSION_HEADER = "X-GitHub-Api-Version"
    internal const val API_VERSION = "2022-11-28"
    internal const val CONNECT_TIMEOUT_MS = 10_000
    internal const val READ_TIMEOUT_MS = 15_000
    internal const val MAX_RESPONSE_BYTES = 512 * 1024
    internal const val MAX_NOTES_CHARS = 16_384

    private const val REPO_RELEASE_TAG_PREFIX = "/alyraffauf/kirakira/releases/tag/"
    private const val REPO_RELEASE_DOWNLOAD_PREFIX = "/alyraffauf/kirakira/releases/download/"
    private val TRUSTED_RELEASE_HOSTS = setOf("github.com")

    data class SemVer(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preRelease: String? = null,
    ) : Comparable<SemVer> {
        val isPreRelease: Boolean
            get() = preRelease != null

        override fun compareTo(other: SemVer): Int {
            major.compareTo(other.major).let { if (it != 0) return it }
            minor.compareTo(other.minor).let { if (it != 0) return it }
            patch.compareTo(other.patch).let { if (it != 0) return it }
            val a = preRelease
            val b = other.preRelease
            if (a == b) return 0
            if (a == null) return 1
            if (b == null) return -1
            return comparePreRelease(a, b)
        }

        override fun toString(): String =
            if (preRelease == null) "$major.$minor.$patch" else "$major.$minor.$patch-$preRelease"
    }

    data class Release(
        val tagName: String,
        val version: SemVer,
        val htmlUrl: String,
        val apkUrl: String?,
        val notes: String,
        val formattedNotes: String = formatReleaseNotes(notes),
    )

    enum class ErrorKind {
        OFFLINE,
        TIMEOUT,
        RATE_LIMITED,
        NOT_FOUND,
        HTTP_ERROR,
        INVALID_RESPONSE,
        UNSUPPORTED_VERSION,
    }

    sealed class Outcome {
        data class UpdateAvailable(val current: SemVer, val release: Release) : Outcome()

        data class UpToDate(val current: SemVer, val release: Release) : Outcome()

        data class AheadOfRelease(val current: SemVer, val release: Release) : Outcome()

        data class Error(val message: String, val kind: ErrorKind) : Outcome()
    }

    internal enum class HttpStatus {
        OK,
        NOT_FOUND,
        RATE_LIMITED,
        SERVER_ERROR,
        UNAVAILABLE,
    }

    internal data class HttpResponse(
        val code: Int,
        val body: String,
        val rateLimitRemaining: String? = null,
        val retryAfter: String? = null,
    )

    internal class ResponseTooLargeException(message: String) : IOException(message)

    internal class InvalidReleaseException(message: String) : Exception(message)

    fun installedVersion(context: Context): String? =
        try {
            context.packageManager
                .getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L),
                )
                .versionName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

    internal fun userAgent(versionName: String): String {
        val clean = versionName.trim().filter { it in '!'..'~' }
        return "KiraKira/${clean.ifEmpty { "unknown" }}"
    }

    fun parseSemVer(raw: String?): SemVer? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        val withoutPrefix =
            if (trimmed[0] == 'v' || trimmed[0] == 'V') trimmed.substring(1) else trimmed
        if (withoutPrefix.isEmpty()) return null

        val plusIdx = withoutPrefix.indexOf('+')
        val mainAndPre =
            if (plusIdx >= 0) {
                val build = withoutPrefix.substring(plusIdx + 1)
                if (!isValidMetaIdentifiers(build)) return null
                withoutPrefix.substring(0, plusIdx)
            } else {
                withoutPrefix
            }

        val dashIdx = mainAndPre.indexOf('-')
        val core: String
        val preRelease: String?
        if (dashIdx >= 0) {
            core = mainAndPre.substring(0, dashIdx)
            preRelease = mainAndPre.substring(dashIdx + 1)
            if (!isValidPreRelease(preRelease)) return null
        } else {
            core = mainAndPre
            preRelease = null
        }

        val parts = core.split('.')
        if (parts.size != 3) return null
        val major = parseCoreInt(parts[0]) ?: return null
        val minor = parseCoreInt(parts[1]) ?: return null
        val patch = parseCoreInt(parts[2]) ?: return null
        return SemVer(major, minor, patch, preRelease)
    }

    private fun parseCoreInt(part: String): Int? {
        if (part.isEmpty()) return null
        if (part.length > 1 && part[0] == '0') return null
        if (!part.all { it in '0'..'9' }) return null
        val value = part.toIntOrNull() ?: return null
        return if (value >= 0) value else null
    }

    private fun isValidPreRelease(pre: String): Boolean {
        if (pre.isEmpty()) return false
        for (id in pre.split('.')) {
            if (id.isEmpty()) return false
            if (!id.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it == '-' }) {
                return false
            }
            if (id.length > 1 && id[0] == '0' && id.all { it in '0'..'9' }) return false
        }
        return true
    }

    private fun isValidMetaIdentifiers(meta: String): Boolean {
        if (meta.isEmpty()) return false
        for (id in meta.split('.')) {
            if (id.isEmpty()) return false
            if (!id.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it == '-' }) {
                return false
            }
        }
        return true
    }

    private fun comparePreRelease(a: String, b: String): Int {
        val partsA = a.split('.')
        val partsB = b.split('.')
        val count = minOf(partsA.size, partsB.size)
        for (i in 0 until count) {
            val left = partsA[i]
            val right = partsB[i]
            if (left == right) continue
            val leftNum = left.all { it in '0'..'9' }
            val rightNum = right.all { it in '0'..'9' }
            val cmp =
                when {
                    leftNum && rightNum -> compareUnsignedDecimal(left, right)
                    leftNum -> -1
                    rightNum -> 1
                    else -> left.compareTo(right)
                }
            if (cmp != 0) return cmp
        }
        return partsA.size.compareTo(partsB.size)
    }

    private fun compareUnsignedDecimal(a: String, b: String): Int {
        val normA = a.trimStart('0').ifEmpty { "0" }
        val normB = b.trimStart('0').ifEmpty { "0" }
        if (normA.length != normB.length) return normA.length.compareTo(normB.length)
        return normA.compareTo(normB)
    }

    fun isTrustedReleaseUrl(raw: String?, expectedTag: String? = null): Boolean {
        val uri = parseTrustedGitHubUri(raw) ?: return false
        val path = uri.rawPath ?: return false
        if (!path.startsWith(REPO_RELEASE_TAG_PREFIX)) return false
        val tag = path.removePrefix(REPO_RELEASE_TAG_PREFIX)
        return isValidTagSegment(tag, expectedTag)
    }

    fun isTrustedDownloadUrl(raw: String?, expectedTag: String? = null): Boolean {
        val uri = parseTrustedGitHubUri(raw) ?: return false
        val path = uri.rawPath ?: return false
        if (!path.startsWith(REPO_RELEASE_DOWNLOAD_PREFIX)) return false
        val remainder = path.removePrefix(REPO_RELEASE_DOWNLOAD_PREFIX)
        val slash = remainder.indexOf('/')
        if (slash <= 0) return false
        val tag = remainder.substring(0, slash)
        val file = remainder.substring(slash + 1)
        return file == APK_ASSET_NAME && isValidTagSegment(tag, expectedTag)
    }

    private fun isValidTagSegment(tag: String, expectedTag: String?): Boolean {
        if (tag.isEmpty() || '/' in tag || '%' in tag || tag == "." || tag == "..") return false
        if (expectedTag != null) return tag == expectedTag
        return parseSemVer(tag) != null
    }

    private fun parseTrustedGitHubUri(raw: String?): URI? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
        val uri =
            try {
                URI(trimmed)
            } catch (_: URISyntaxException) {
                return null
            }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.rawUserInfo != null || uri.userInfo != null) return null
        val authority = uri.rawAuthority ?: return null
        if ('@' in authority || '\\' in authority) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host !in TRUSTED_RELEASE_HOSTS) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.rawPath ?: return null
        if (!path.startsWith("/") || "//" in path || "\\" in path) return null
        if (path.split('/').any { it == ".." || it == "." }) return null
        return uri
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else opt(key) as? String

    internal fun parseRelease(rawJson: String): Release {
        val json = JSONObject(rawJson)
        if (json.optBoolean("draft", false)) {
            throw InvalidReleaseException("Release is a draft")
        }
        val tagName =
            json.stringOrNull("tag_name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw InvalidReleaseException("Missing release tag")
        val version =
            parseSemVer(tagName) ?: throw InvalidReleaseException("Invalid release tag: $tagName")
        val htmlUrl =
            json.stringOrNull("html_url")?.trim()
                ?: throw InvalidReleaseException("Missing release page URL")
        if (!isTrustedReleaseUrl(htmlUrl, expectedTag = tagName)) {
            throw InvalidReleaseException("Untrusted release page URL")
        }
        val notes = json.stringOrNull("body").orEmpty()
        var apkUrl: String? = null
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.stringOrNull("name") != APK_ASSET_NAME) continue
                val downloadUrl = asset.stringOrNull("browser_download_url")?.trim()
                if (isTrustedDownloadUrl(downloadUrl, expectedTag = tagName)) {
                    apkUrl = downloadUrl
                    break
                }
            }
        }
        return Release(
            tagName = tagName,
            version = version,
            htmlUrl = htmlUrl,
            apkUrl = apkUrl,
            notes = notes,
            formattedNotes = formatReleaseNotes(notes),
        )
    }

    internal fun evaluate(installedVersion: String, release: Release): Outcome {
        val current =
            parseSemVer(installedVersion)
                ?: return Outcome.Error(
                    "Could not read the installed KiraKira version.",
                    ErrorKind.UNSUPPORTED_VERSION,
                )
        val cmp = current.compareTo(release.version)
        return when {
            cmp < 0 -> Outcome.UpdateAvailable(current, release)
            cmp == 0 -> Outcome.UpToDate(current, release)
            else -> Outcome.AheadOfRelease(current, release)
        }
    }

    internal fun classifyHttpStatus(
        code: Int,
        rateLimitRemaining: String? = null,
        retryAfter: String? = null,
    ): HttpStatus =
        when (code) {
            200 -> HttpStatus.OK
            404 -> HttpStatus.NOT_FOUND
            429 -> HttpStatus.RATE_LIMITED
            403 ->
                if (rateLimitRemaining?.trim() == "0" || !retryAfter.isNullOrBlank()) {
                    HttpStatus.RATE_LIMITED
                } else {
                    HttpStatus.UNAVAILABLE
                }
            in 500..599 -> HttpStatus.SERVER_ERROR
            else -> HttpStatus.UNAVAILABLE
        }

    internal fun readBounded(input: InputStream, maxBytes: Int = MAX_RESPONSE_BYTES): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw ResponseTooLargeException("Response exceeded $maxBytes bytes")
            }
            out.write(buffer, 0, read)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    internal fun fetch(
        connection: HttpURLConnection,
        versionName: String,
        maxBytes: Int = MAX_RESPONSE_BYTES,
    ): HttpResponse {
        connection.requestMethod = "GET"
        connection.instanceFollowRedirects = false
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.setRequestProperty("Accept", ACCEPT_HEADER)
        connection.setRequestProperty(API_VERSION_HEADER, API_VERSION)
        connection.setRequestProperty("User-Agent", userAgent(versionName))
        try {
            val code = connection.responseCode
            val remaining = connection.getHeaderField("X-RateLimit-Remaining")
            val retryAfter = connection.getHeaderField("Retry-After")
            val body =
                if (code == 200) {
                    val declaredLength = connection.contentLengthLong
                    if (declaredLength > maxBytes) {
                        throw ResponseTooLargeException("Response exceeded $maxBytes bytes")
                    }
                    connection.inputStream.use { readBounded(it, maxBytes) }
                } else {
                    ""
                }
            return HttpResponse(code, body, remaining, retryAfter)
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchLatest(versionName: String): HttpResponse {
        val url = URI.create(LATEST_RELEASE_URL).toURL()
        val connection =
            url.openConnection() as? HttpsURLConnection
                ?: throw IOException("Expected HTTPS connection")
        return fetch(connection, versionName)
    }

    fun check(installedVersion: String): Outcome =
        check(installedVersion) { fetchLatest(installedVersion) }

    internal fun check(
        installedVersion: String,
        fetcher: () -> HttpResponse,
    ): Outcome {
        if (parseSemVer(installedVersion) == null) {
            return Outcome.Error(
                "Could not read the installed KiraKira version.",
                ErrorKind.UNSUPPORTED_VERSION,
            )
        }
        val response =
            try {
                fetcher()
            } catch (_: SocketTimeoutException) {
                return Outcome.Error("Update check timed out. Try again later.", ErrorKind.TIMEOUT)
            } catch (_: UnknownHostException) {
                return Outcome.Error(
                    "Could not reach GitHub. Check your internet connection.",
                    ErrorKind.OFFLINE,
                )
            } catch (_: ConnectException) {
                return Outcome.Error(
                    "Could not reach GitHub. Check your internet connection.",
                    ErrorKind.OFFLINE,
                )
            } catch (_: NoRouteToHostException) {
                return Outcome.Error(
                    "Could not reach GitHub. Check your internet connection.",
                    ErrorKind.OFFLINE,
                )
            } catch (_: SSLException) {
                return Outcome.Error(
                    "Could not verify a secure connection to GitHub.",
                    ErrorKind.HTTP_ERROR,
                )
            } catch (_: ResponseTooLargeException) {
                return Outcome.Error(
                    "Unexpected response size from GitHub.",
                    ErrorKind.INVALID_RESPONSE,
                )
            } catch (_: IOException) {
                return Outcome.Error(
                    "Could not check for updates. Check your internet connection.",
                    ErrorKind.OFFLINE,
                )
            }

        when (classifyHttpStatus(response.code, response.rateLimitRemaining, response.retryAfter)) {
            HttpStatus.OK -> {}
            HttpStatus.NOT_FOUND ->
                return Outcome.Error(
                    "No published releases were found on GitHub.",
                    ErrorKind.NOT_FOUND,
                )
            HttpStatus.RATE_LIMITED ->
                return Outcome.Error(
                    "GitHub rate limit reached. Try again later.",
                    ErrorKind.RATE_LIMITED,
                )
            HttpStatus.SERVER_ERROR ->
                return Outcome.Error(
                    "GitHub is temporarily unavailable. Try again later.",
                    ErrorKind.HTTP_ERROR,
                )
            HttpStatus.UNAVAILABLE ->
                return Outcome.Error(
                    "Could not check for updates (HTTP ${response.code}).",
                    ErrorKind.HTTP_ERROR,
                )
        }

        val release =
            try {
                parseRelease(response.body)
            } catch (_: InvalidReleaseException) {
                return Outcome.Error(
                    "Could not read release information from GitHub.",
                    ErrorKind.INVALID_RESPONSE,
                )
            } catch (_: JSONException) {
                return Outcome.Error(
                    "Could not read release information from GitHub.",
                    ErrorKind.INVALID_RESPONSE,
                )
            }

        return evaluate(installedVersion, release)
    }

    fun formatReleaseNotes(raw: String, maxChars: Int = MAX_NOTES_CHARS): String {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isEmpty()) return "No release notes provided."
        val limit = maxOf(1, maxChars)
        val out = StringBuilder(minOf(normalized.length, limit + 1))
        var truncated = false
        var blankRun = 0
        var lineStart = 0
        while (lineStart <= normalized.length) {
            val nl = normalized.indexOf('\n', lineStart)
            val lineEnd = if (nl >= 0) nl else normalized.length
            val trimmed = normalized.substring(lineStart, lineEnd).trim()
            lineStart = if (nl >= 0) nl + 1 else normalized.length + 1
            if (trimmed.isEmpty()) {
                blankRun++
                if (blankRun <= 1 && out.isNotEmpty()) {
                    if (out.length >= limit) {
                        truncated = true
                        break
                    }
                    out.append('\n')
                }
                continue
            }
            val cleaned =
                when {
                    trimmed.startsWith("#") -> trimmed.dropWhile { it == '#' }.trim()
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                        "• " + trimmed.substring(2).trim()
                    else -> trimmed
                }
            val stripped = stripInlineMarkdown(cleaned).trim()
            if (stripped.isEmpty()) continue
            blankRun = 0
            val separator = if (out.isNotEmpty()) 1 else 0
            val remaining = limit - out.length - separator
            if (remaining <= 0) {
                truncated = true
                break
            }
            if (separator == 1) out.append('\n')
            if (stripped.length > remaining) {
                var cut = remaining
                if (cut > 0 && Character.isHighSurrogate(stripped[cut - 1])) {
                    cut--
                }
                out.append(stripped, 0, cut)
                truncated = true
                break
            }
            out.append(stripped)
        }
        val text = out.toString().trim()
        if (text.isEmpty()) return "No release notes provided."
        return if (truncated) text.trimEnd() + "…" else text
    }

    /** Linear-time Markdown link and emphasis stripper; visits every character at most once. */
    internal fun stripInlineMarkdown(text: CharSequence): String {
        val n = text.length
        val unlinked = StringBuilder(n)
        var i = 0
        while (i < n) {
            if (text[i] == '[') {
                var j = i + 1
                while (j < n && text[j] != ']' && text[j] != '[') {
                    j++
                }
                if (j < n && text[j] == ']' && j + 1 < n && text[j + 1] == '(') {
                    var k = j + 2
                    while (k < n && text[k] != ')' && text[k] != '[' && !text[k].isWhitespace()) {
                        k++
                    }
                    if (k < n && text[k] == ')' && j > i + 1 && k > j + 2) {
                        unlinked.append(text, i + 1, j)
                        i = k + 1
                    } else {
                        unlinked.append(text, i, k)
                        i = k
                    }
                } else {
                    unlinked.append(text, i, j)
                    i = j
                }
            } else {
                unlinked.append(text[i])
                i++
            }
        }
        val out = StringBuilder(unlinked.length)
        var p = 0
        val m = unlinked.length
        while (p < m) {
            val c = unlinked[p]
            if (c == '`') {
                p++
            } else if ((c == '*' || c == '_') && p + 1 < m && unlinked[p + 1] == c) {
                p += 2
            } else {
                out.append(c)
                p++
            }
        }
        return out.toString()
    }
}
