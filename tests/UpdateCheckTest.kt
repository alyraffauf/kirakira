package town.aly.kirakira

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

object UpdateCheckTest {
    @JvmStatic
    fun main(args: Array<String>) {
        semVerParsingTests()
        semVerComparisonTests()
        urlValidationTests()
        releaseJsonParsingTests()
        httpAndErrorHandlingTests()
        boundedReadAndHttpTransportTests()
        releaseNotesFormattingTests()
        println("UpdateCheck semver, JSON parsing, URL validation and HTTP error checks passed")
    }

    private fun semVerParsingTests() {
        check(UpdateCheck.parseSemVer("0.8.0") == UpdateCheck.SemVer(0, 8, 0))
        check(UpdateCheck.parseSemVer("v0.8.0") == UpdateCheck.SemVer(0, 8, 0))
        check(UpdateCheck.parseSemVer("V1.2.3") == UpdateCheck.SemVer(1, 2, 3))
        check(UpdateCheck.parseSemVer("  v10.20.30  ") == UpdateCheck.SemVer(10, 20, 30))
        check(
            UpdateCheck.parseSemVer("v0.9.0-beta.1") == UpdateCheck.SemVer(0, 9, 0, "beta.1")
        )
        check(
            UpdateCheck.parseSemVer("0.9.0-rc.1+20261215") == UpdateCheck.SemVer(0, 9, 0, "rc.1")
        )
        check(UpdateCheck.parseSemVer("0.8.0+local.1") == UpdateCheck.SemVer(0, 8, 0))
        check(UpdateCheck.parseSemVer("0.8.0-0a") == UpdateCheck.SemVer(0, 8, 0, "0a"))

        val malformed =
            listOf(
                null,
                "",
                "   ",
                "v",
                "vv0.8.0",
                "0.8",
                "v0.8",
                "1.2.3.4",
                "01.0.0",
                "0.08.0",
                "0.8.00",
                "-1.0.0",
                "0.-1.0",
                "+1.0.0",
                "0.8.x",
                "latest",
                "v0.8.0-",
                "v0.8.0+",
                "v0.8.0-alpha..1",
                "v0.8.0-01",
                "v0.8.0-beta!",
                "v0.8.0+build!",
                "v0.8.0+build..1",
                "v999999999999.0.0",
                "0.8.0 beta",
            )
        for (raw in malformed) {
            check(UpdateCheck.parseSemVer(raw) == null) { "Expected invalid SemVer for: $raw" }
        }
    }

    private fun semVerComparisonTests() {
        fun ver(s: String) = checkNotNull(UpdateCheck.parseSemVer(s))

        check(ver("0.8.0").compareTo(ver("v0.8.0")) == 0)
        check(ver("0.8.0+a").compareTo(ver("0.8.0+b")) == 0)
        check(ver("0.8.0") < ver("0.8.1"))
        check(ver("0.8.9") < ver("0.9.0"))
        check(ver("0.9.9") < ver("1.0.0"))
        check(ver("0.9.0") < ver("0.10.0"))
        check(ver("0.8.1") > ver("0.8.0"))
        check(ver("0.9.0-dev") > ver("0.8.0"))

        val ordered =
            listOf(
                "0.8.0-1",
                "0.8.0-2",
                "0.8.0-10",
                "0.8.0-alpha",
                "0.8.0-alpha.1",
                "0.8.0-alpha.beta",
                "0.8.0-beta",
                "0.8.0-beta.2",
                "0.8.0-beta.11",
                "0.8.0-rc.1",
                "0.8.0",
                "0.8.1-alpha",
                "0.8.1",
            ).map(::ver)
        for (i in ordered.indices) {
            for (j in i + 1 until ordered.size) {
                check(ordered[i] < ordered[j]) {
                    "Expected ${ordered[i]} < ${ordered[j]}"
                }
                check(ordered[j] > ordered[i]) {
                    "Expected ${ordered[j]} > ${ordered[i]}"
                }
            }
        }
    }

    private fun urlValidationTests() {
        val validReleaseUrls =
            listOf(
                "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0",
                "https://github.com:443/alyraffauf/kirakira/releases/tag/v0.9.0",
                "HTTPS://GITHUB.COM/alyraffauf/kirakira/releases/tag/v0.9.0",
            )
        for (url in validReleaseUrls) {
            check(UpdateCheck.isTrustedReleaseUrl(url)) { "Expected trusted release URL: $url" }
            check(UpdateCheck.isTrustedReleaseUrl(url, expectedTag = "v0.9.0")) {
                "Expected matching-tag release URL: $url"
            }
            check(!UpdateCheck.isTrustedReleaseUrl(url, expectedTag = "v0.9.1")) {
                "Accepted mismatched-tag release URL: $url"
            }
            check(!UpdateCheck.isTrustedDownloadUrl(url)) {
                "Release page URL must NOT be accepted as download URL: $url"
            }
        }

        val validDownloadUrls =
            listOf(
                "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk",
                "https://github.com:443/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk",
                "HTTPS://GITHUB.COM/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk",
            )
        for (url in validDownloadUrls) {
            check(UpdateCheck.isTrustedDownloadUrl(url)) { "Expected trusted download URL: $url" }
            check(UpdateCheck.isTrustedDownloadUrl(url, expectedTag = "v0.9.0")) {
                "Expected matching-tag download URL: $url"
            }
            check(!UpdateCheck.isTrustedDownloadUrl(url, expectedTag = "v0.9.1")) {
                "Accepted mismatched-tag download URL: $url"
            }
            check(!UpdateCheck.isTrustedReleaseUrl(url)) {
                "Download URL must NOT be accepted as release page URL: $url"
            }
        }

        val untrustedUrls =
            listOf(
                null,
                "",
                "   ",
                "http://github.com/alyraffauf/kirakira/releases/tag/v0.9.0",
                "http://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk",
                "https://github.com/otheruser/evilrepo/releases/tag/v0.9.0",
                "https://github.com/otheruser/evilrepo/releases/download/v0.9.0/kirakira.apk",
                "https://github.com/alyraffauf/otherrepo/releases/download/v0.9.0/kirakira.apk",
                "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/other.apk",
                "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/sub/kirakira.apk",
                "https://github.com/alyraffauf/kirakira/releases/download/../other/kirakira.apk",
                "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk?foo=bar",
                "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0#frag",
                "https://github.com/alyraffauf/kirakira/releases/tag/not-a-version",
                "https://github.com/alyraffauf/kirakira/releases/download/not-a-version/kirakira.apk",
                "https://objects.githubusercontent.com/github-production-release-asset-123/kirakira.apk?X-Amz-Signature=abc",
                "https://github.com.evil.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk",
                "https://objects.githubusercontent.com.evil.com/kirakira.apk",
                "https://raw.githubusercontent.com/alyraffauf/kirakira/main/kirakira.apk",
                "https://evil.com/kirakira.apk",
                "https://github.com@evil.com/kirakira.apk",
                "https://user:pass@github.com/alyraffauf/kirakira/releases/tag/v0.9.0",
                "https://github.com:8443/alyraffauf/kirakira/releases/tag/v0.9.0",
                "https://github.com",
                "javascript:alert(1)",
                "file:///data/local/tmp/kirakira.apk",
                "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0\nEvil: 1",
                "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0 bad",
            )
        for (url in untrustedUrls) {
            check(!UpdateCheck.isTrustedReleaseUrl(url)) { "Accepted untrusted release URL: $url" }
            check(!UpdateCheck.isTrustedDownloadUrl(url)) {
                "Accepted untrusted download URL: $url"
            }
        }
    }

    private fun releaseJsonParsingTests() {
        val fullJson =
            """{
                "tag_name": "v0.9.0",
                "html_url": "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0",
                "body": "## 0.9.0\r\n\r\n- Added update check",
                "draft": false,
                "assets": [
                    {
                        "name": "kirakira.apk.sha256",
                        "browser_download_url": "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk.sha256"
                    },
                    {
                        "name": "kirakira.apk",
                        "browser_download_url": "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk"
                    }
                ]
            }"""
        val parsed = UpdateCheck.parseRelease(fullJson)
        check(parsed.tagName == "v0.9.0")
        check(parsed.version == UpdateCheck.SemVer(0, 9, 0))
        check(parsed.htmlUrl == "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0")
        check(
            parsed.apkUrl ==
                "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk"
        )
        check(parsed.notes.contains("Added update check"))

        // Another repo's APK or mismatched tag URL is ignored (falls back to apkUrl == null).
        val crossRepoAssetJson =
            """{
                "tag_name": "v0.9.1",
                "html_url": "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.1",
                "body": null,
                "assets": [
                    {
                        "name": "kirakira.apk",
                        "browser_download_url": "https://github.com/attacker/fake/releases/download/v0.9.1/kirakira.apk"
                    },
                    {
                        "name": "kirakira.apk",
                        "browser_download_url": "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk"
                    }
                ]
            }"""
        val crossRepoParsed = UpdateCheck.parseRelease(crossRepoAssetJson)
        check(crossRepoParsed.notes.isEmpty()) { "JSON null body became: ${crossRepoParsed.notes}" }
        check(crossRepoParsed.formattedNotes == "No release notes provided.")
        check(crossRepoParsed.apkUrl == null) {
            "Cross-repo or mismatched-tag APK URL must be rejected: ${crossRepoParsed.apkUrl}"
        }

        // Missing kirakira.apk asset falls back cleanly to apkUrl == null.
        val missingAssetJson =
            """{
                "tag_name": "v0.9.0",
                "html_url": "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0",
                "body": "Source only",
                "assets": [
                    {
                        "name": "checksums.txt",
                        "browser_download_url": "https://github.com/alyraffauf/kirakira/releases/download/v0.9.0/checksums.txt"
                    }
                ]
            }"""
        val missingAsset = UpdateCheck.parseRelease(missingAssetJson)
        check(missingAsset.apkUrl == null)
        check(missingAsset.htmlUrl == "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0")

        // Untrusted asset URL is ignored (falls back to apkUrl == null).
        val untrustedAssetJson =
            """{
                "tag_name": "v0.9.0",
                "html_url": "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0",
                "body": "Notes",
                "assets": [
                    {
                        "name": "kirakira.apk",
                        "browser_download_url": "https://evil.example/kirakira.apk"
                    }
                ]
            }"""
        val untrustedAsset = UpdateCheck.parseRelease(untrustedAssetJson)
        check(untrustedAsset.apkUrl == null)

        // HTTP (non-HTTPS) asset URL is also ignored.
        val httpAssetJson =
            """{
                "tag_name": "v0.9.0",
                "html_url": "https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0",
                "assets": [
                    {
                        "name": "kirakira.apk",
                        "browser_download_url": "http://github.com/alyraffauf/kirakira/releases/download/v0.9.0/kirakira.apk"
                    }
                ]
            }"""
        check(UpdateCheck.parseRelease(httpAssetJson).apkUrl == null)

        // Invalid releases must throw InvalidReleaseException.
        val invalidReleases =
            listOf(
                """{"tag_name":"v0.9.0","html_url":"https://evil.com/v0.9.0"}""",
                """{"tag_name":"v0.9.0","html_url":"https://github.com/other/repo/releases/tag/v0.9.0"}""",
                """{"tag_name":"v0.9.0","html_url":"https://github.com/alyraffauf/kirakira/releases/tag/v0.9.1"}""",
                """{"tag_name":"v0.9.0","html_url":"http://github.com/alyraffauf/kirakira/releases/tag/v0.9.0"}""",
                """{"tag_name":"v0.9.0","html_url":null}""",
                """{"tag_name":"not-semver","html_url":"https://github.com/alyraffauf/kirakira/releases/tag/not-semver"}""",
                """{"tag_name":null,"html_url":"https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0"}""",
                """{"tag_name":"v0.9.0","html_url":"https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0","draft":true}""",
            )
        for (raw in invalidReleases) {
            var threw = false
            try {
                UpdateCheck.parseRelease(raw)
            } catch (_: UpdateCheck.InvalidReleaseException) {
                threw = true
            }
            check(threw) { "Expected InvalidReleaseException for: $raw" }
        }
    }

    private fun httpAndErrorHandlingTests() {
        fun releaseJson(tag: String, includeApk: Boolean = true): String {
            val assets =
                if (includeApk) {
                    """[{"name":"kirakira.apk","browser_download_url":"https://github.com/alyraffauf/kirakira/releases/download/$tag/kirakira.apk"}]"""
                } else {
                    "[]"
                }
            return """{"tag_name":"$tag","html_url":"https://github.com/alyraffauf/kirakira/releases/tag/$tag","body":"Release $tag","assets":$assets}"""
        }

        // Update available (patch, minor, major, pre-release -> stable).
        for ((installed, remote) in
            listOf("0.8.0" to "v0.8.1", "0.8.0" to "v0.9.0", "0.8.0" to "v1.0.0", "0.8.0-rc.1" to "v0.8.0")) {
            val outcome =
                UpdateCheck.check(installed) {
                    UpdateCheck.HttpResponse(200, releaseJson(remote))
                }
            check(outcome is UpdateCheck.Outcome.UpdateAvailable) {
                "Expected UpdateAvailable for $installed -> $remote, got $outcome"
            }
            check(outcome.release.apkUrl != null)
        }

        // Update available with missing asset fallback.
        val fallback =
            UpdateCheck.check("0.8.0") {
                UpdateCheck.HttpResponse(200, releaseJson("v0.9.0", includeApk = false))
            }
        check(fallback is UpdateCheck.Outcome.UpdateAvailable && fallback.release.apkUrl == null)

        // Up to date.
        val upToDate =
            UpdateCheck.check("0.8.0") {
                UpdateCheck.HttpResponse(200, releaseJson("v0.8.0"))
            }
        check(upToDate is UpdateCheck.Outcome.UpToDate && upToDate.current.toString() == "0.8.0")

        // Ahead of latest release (dev builds).
        for (dev in listOf("0.8.1", "0.9.0-dev", "1.0.0")) {
            val ahead =
                UpdateCheck.check(dev) {
                    UpdateCheck.HttpResponse(200, releaseJson("v0.8.0"))
                }
            check(ahead is UpdateCheck.Outcome.AheadOfRelease) {
                "Expected AheadOfRelease for $dev vs v0.8.0, got $ahead"
            }
        }

        // Invalid installed version returns error without calling network fetcher.
        var called = false
        val badInstalled =
            UpdateCheck.check("not-a-version") {
                called = true
                UpdateCheck.HttpResponse(200, releaseJson("v0.9.0"))
            }
        check(!called) { "Fetcher should not run for unparseable installed version" }
        check(
            badInstalled is UpdateCheck.Outcome.Error &&
                badInstalled.kind == UpdateCheck.ErrorKind.UNSUPPORTED_VERSION
        )

        // HTTP status classification and mapping.
        check(UpdateCheck.classifyHttpStatus(200) == UpdateCheck.HttpStatus.OK)
        check(UpdateCheck.classifyHttpStatus(404) == UpdateCheck.HttpStatus.NOT_FOUND)
        check(UpdateCheck.classifyHttpStatus(429) == UpdateCheck.HttpStatus.RATE_LIMITED)
        check(
            UpdateCheck.classifyHttpStatus(403, rateLimitRemaining = "0") ==
                UpdateCheck.HttpStatus.RATE_LIMITED
        )
        check(
            UpdateCheck.classifyHttpStatus(403, retryAfter = "60") ==
                UpdateCheck.HttpStatus.RATE_LIMITED
        )
        check(UpdateCheck.classifyHttpStatus(403) == UpdateCheck.HttpStatus.UNAVAILABLE)
        check(UpdateCheck.classifyHttpStatus(500) == UpdateCheck.HttpStatus.SERVER_ERROR)
        check(UpdateCheck.classifyHttpStatus(503) == UpdateCheck.HttpStatus.SERVER_ERROR)
        check(UpdateCheck.classifyHttpStatus(302) == UpdateCheck.HttpStatus.UNAVAILABLE)

        val statusCases =
            listOf(
                UpdateCheck.HttpResponse(404, "") to UpdateCheck.ErrorKind.NOT_FOUND,
                UpdateCheck.HttpResponse(429, "") to UpdateCheck.ErrorKind.RATE_LIMITED,
                UpdateCheck.HttpResponse(403, "", rateLimitRemaining = "0") to
                    UpdateCheck.ErrorKind.RATE_LIMITED,
                UpdateCheck.HttpResponse(403, "") to UpdateCheck.ErrorKind.HTTP_ERROR,
                UpdateCheck.HttpResponse(503, "") to UpdateCheck.ErrorKind.HTTP_ERROR,
                UpdateCheck.HttpResponse(302, "") to UpdateCheck.ErrorKind.HTTP_ERROR,
                UpdateCheck.HttpResponse(200, "{not-json") to UpdateCheck.ErrorKind.INVALID_RESPONSE,
                UpdateCheck.HttpResponse(200, """{"tag_name":"bad","html_url":"https://github.com/a/b"}""") to
                    UpdateCheck.ErrorKind.INVALID_RESPONSE,
            )
        for ((resp, expectedKind) in statusCases) {
            val result = UpdateCheck.check("0.8.0") { resp }
            check(result is UpdateCheck.Outcome.Error && result.kind == expectedKind) {
                "Expected $expectedKind for HTTP ${resp.code}, got $result"
            }
            check(result.message.isNotBlank())
        }

        // Network exception mapping.
        val exceptionCases =
            listOf(
                UnknownHostException("api.github.com") to UpdateCheck.ErrorKind.OFFLINE,
                ConnectException("unreachable") to UpdateCheck.ErrorKind.OFFLINE,
                NoRouteToHostException("no route") to UpdateCheck.ErrorKind.OFFLINE,
                IOException("reset") to UpdateCheck.ErrorKind.OFFLINE,
                SocketTimeoutException("timed out") to UpdateCheck.ErrorKind.TIMEOUT,
                SSLException("cert failed") to UpdateCheck.ErrorKind.HTTP_ERROR,
                UpdateCheck.ResponseTooLargeException("too big") to
                    UpdateCheck.ErrorKind.INVALID_RESPONSE,
            )
        for ((ex, expectedKind) in exceptionCases) {
            val result = UpdateCheck.check("0.8.0") { throw ex }
            check(result is UpdateCheck.Outcome.Error && result.kind == expectedKind) {
                "Expected $expectedKind for ${ex.javaClass.simpleName}, got $result"
            }
        }
    }

    private fun boundedReadAndHttpTransportTests() {
        // Exact limit succeeds, limit + 1 fails.
        val exact = ByteArray(1024) { 'a'.code.toByte() }
        check(UpdateCheck.readBounded(ByteArrayInputStream(exact), 1024).length == 1024)
        var tooLarge = false
        try {
            UpdateCheck.readBounded(ByteArrayInputStream(ByteArray(1025) { 'a'.code.toByte() }), 1024)
        } catch (_: UpdateCheck.ResponseTooLargeException) {
            tooLarge = true
        }
        check(tooLarge) { "Expected ResponseTooLargeException when body exceeds maxBytes" }

        // User-Agent formatting & sanitization.
        check(UpdateCheck.userAgent("0.8.0") == "KiraKira/0.8.0")
        check(UpdateCheck.userAgent(" 0.8.0\r\nEvil: 1 ") == "KiraKira/0.8.0Evil:1")
        check(UpdateCheck.userAgent("   ") == "KiraKira/unknown")

        // Real HttpURLConnection verification against local loopback server.
        val seenAccept = AtomicReference<String?>()
        val seenApiVersion = AtomicReference<String?>()
        val seenUserAgent = AtomicReference<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/latest") { exchange ->
                seenAccept.set(exchange.requestHeaders.getFirst("Accept"))
                seenApiVersion.set(exchange.requestHeaders.getFirst("X-GitHub-Api-Version"))
                seenUserAgent.set(exchange.requestHeaders.getFirst("User-Agent"))
                val payload =
                    """{"tag_name":"v0.9.0","html_url":"https://github.com/alyraffauf/kirakira/releases/tag/v0.9.0","body":"Notes","assets":[]}"""
                        .toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            server.createContext("/redirect") { exchange ->
                exchange.responseHeaders.add("Location", "/latest")
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            server.createContext("/ratelimit") { exchange ->
                exchange.responseHeaders.add("X-RateLimit-Remaining", "0")
                exchange.sendResponseHeaders(403, -1)
                exchange.close()
            }
            server.createContext("/huge") { exchange ->
                val payload = ByteArray(2048) { 'x'.code.toByte() }
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            server.start()
            val port = server.address.port

            fun open(path: String): HttpURLConnection =
                URI.create("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection

            val ok = UpdateCheck.fetch(open("/latest"), "0.8.0")
            check(ok.code == 200)
            check(seenAccept.get() == "application/vnd.github+json")
            check(seenApiVersion.get() == "2022-11-28")
            check(seenUserAgent.get() == "KiraKira/0.8.0")
            val checked = UpdateCheck.check("0.8.0") { ok }
            check(checked is UpdateCheck.Outcome.UpdateAvailable)

            // Redirects must NOT be followed.
            val redirect = UpdateCheck.fetch(open("/redirect"), "0.8.0")
            check(redirect.code == 302) { "Expected 302 without following redirect, got ${redirect.code}" }

            // Rate limit header preserved on 403.
            val limited = UpdateCheck.fetch(open("/ratelimit"), "0.8.0")
            check(limited.code == 403 && limited.rateLimitRemaining == "0")
            val limitedOutcome = UpdateCheck.check("0.8.0") { limited }
            check(
                limitedOutcome is UpdateCheck.Outcome.Error &&
                    limitedOutcome.kind == UpdateCheck.ErrorKind.RATE_LIMITED
            )

            // Oversized response rejected.
            var rejectedHuge = false
            try {
                UpdateCheck.fetch(open("/huge"), "0.8.0", maxBytes = 512)
            } catch (_: UpdateCheck.ResponseTooLargeException) {
                rejectedHuge = true
            }
            check(rejectedHuge) { "Expected ResponseTooLargeException for oversized HTTP response" }
        } finally {
            server.stop(0)
        }
    }

    private fun releaseNotesFormattingTests() {
        check(UpdateCheck.formatReleaseNotes("") == "No release notes provided.")
        check(UpdateCheck.formatReleaseNotes("   \r\n  ") == "No release notes provided.")
        val formatted =
            UpdateCheck.formatReleaseNotes(
                "## 0.9.0\r\n\r\n\r\n- **Updates:** Check [GitHub Releases](https://github.com/alyraffauf/kirakira/releases) for `kirakira.apk`.\r\n* Second item\r\n"
            )
        check(
            formatted ==
                "0.9.0\n\n• Updates: Check GitHub Releases for kirakira.apk.\n• Second item"
        ) { "Unexpected formatted notes:\n$formatted" }

        // Bounded output truncates cleanly on ASCII and never splits a UTF-16 surrogate pair.
        val bounded = UpdateCheck.formatReleaseNotes("a".repeat(200), maxChars = 50)
        check(bounded.length == 51 && bounded.endsWith("…")) { "Unexpected bounded notes: $bounded" }
        val emojiBoundary = UpdateCheck.formatReleaseNotes("a".repeat(9) + "\uD83D\uDE00more", maxChars = 10)
        check(emojiBoundary == "a".repeat(9) + "…") {
            "Surrogate pair was split during truncation: $emojiBoundary"
        }
        check(emojiBoundary.none { Character.isHighSurrogate(it) || Character.isLowSurrogate(it) })
        val emojiIncluded = UpdateCheck.formatReleaseNotes("a".repeat(8) + "\uD83D\uDE00more", maxChars = 10)
        check(emojiIncluded == "a".repeat(8) + "\uD83D\uDE00…") {
            "Complete surrogate pair should be preserved: $emojiIncluded"
        }

        // Linear time on pathological unmatched brackets and unterminated links in separate calls.
        val bracketsStartNs = System.nanoTime()
        val bracketsOut = UpdateCheck.formatReleaseNotes("[".repeat(40_000))
        val bracketsMs = (System.nanoTime() - bracketsStartNs) / 1_000_000L
        check(bracketsOut.length == UpdateCheck.MAX_NOTES_CHARS + 1 && bracketsOut.endsWith("…")) {
            "Unexpected bracket output length: ${bracketsOut.length}"
        }
        check(bracketsMs < 500L) { "formatReleaseNotes took ${bracketsMs}ms on bracket input" }

        val linksStartNs = System.nanoTime()
        val linksOut = UpdateCheck.formatReleaseNotes("[a](".repeat(10_000))
        val linksMs = (System.nanoTime() - linksStartNs) / 1_000_000L
        check(linksOut.length == UpdateCheck.MAX_NOTES_CHARS + 1 && linksOut.endsWith("…")) {
            "Unexpected unterminated link output length: ${linksOut.length}"
        }
        check(linksMs < 500L) { "formatReleaseNotes took ${linksMs}ms on unterminated link input" }
    }
}
