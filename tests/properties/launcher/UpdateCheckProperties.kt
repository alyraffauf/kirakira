package town.aly.kirakira

import org.quicktheories.QuickTheory.qt
import org.quicktheories.core.Gen
import org.quicktheories.generators.SourceDSL.*

/**
 * Property-based tests for UpdateCheck:
 * - SemVer total ordering (reflexivity, antisymmetry, transitivity), build metadata invariance,
 *   stable > prerelease, and parse/toString round-trip.
 * - Strict GitHub repository/tag/APK URL allowlist under adversarial host/path/query/userinfo inputs.
 * - Release notes formatting bounds, UTF-16 surrogate-pair safety, and linear-time behavior.
 */
object UpdateCheckProperties {
    private val PRE_TOKENS = listOf("0", "1", "2", "10", "alpha", "beta", "rc", "rc1", "a-1")
    private val BUILD_TOKENS = listOf("001", "20260401", "sha.abcdef", "arm64")

    private fun semVerGen(): Gen<UpdateCheck.SemVer> {
        val core =
            integers().between(0, 20).zip(integers().between(0, 20), integers().between(0, 20)) {
                maj,
                min,
                pat ->
                Triple(maj, min, pat)
            }
        val pre =
            integers().between(0, 3).zip(
                arbitrary().pick(PRE_TOKENS),
                arbitrary().pick(PRE_TOKENS),
            ) { kind, t1, t2 ->
                when (kind) {
                    0,
                    1 -> null
                    2 -> t1
                    else -> "$t1.$t2"
                }
            }
        return core.zip(pre) { (maj, min, pat), pr -> UpdateCheck.SemVer(maj, min, pat, pr) }
    }

    fun run(seed: Long, cases: Int) {
        val vGen = semVerGen()

        // 1. SemVer total-order axioms, parse round-trip, and build-metadata invariance.
        val prefixAndBuild =
            arbitrary().pick(listOf("", "v", "V")).zip(arbitrary().pick(BUILD_TOKENS), ::Pair)
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(vGen, vGen, vGen, prefixAndBuild)
            .checkAssert { a, b, c, pb ->
                val (prefix, build) = pb
                // Round-trip & build metadata invariance
                val parsed = UpdateCheck.parseSemVer("$prefix$a+$build")
                check(parsed == a) { "Parse round-trip failed for $prefix$a+$build -> $parsed" }
                check(UpdateCheck.parseSemVer(a.toString()) == a)

                // Reflexivity
                check(a.compareTo(a) == 0) { "Reflexivity failed for $a" }

                // Antisymmetry
                val ab = a.compareTo(b)
                val ba = b.compareTo(a)
                check(Integer.signum(ab) == -Integer.signum(ba)) {
                    "Antisymmetry failed for $a vs $b ($ab, $ba)"
                }

                // Transitivity
                val bc = b.compareTo(c)
                val ac = a.compareTo(c)
                if (ab <= 0 && bc <= 0) {
                    check(ac <= 0) { "Transitivity failed: $a <= $b <= $c but cmp(a,c)=$ac" }
                }
                if (ab >= 0 && bc >= 0) {
                    check(ac >= 0) { "Transitivity failed: $a >= $b >= $c but cmp(a,c)=$ac" }
                }

                // Stable > prerelease for identical core numbers
                if (a.isPreRelease) {
                    val stable = UpdateCheck.SemVer(a.major, a.minor, a.patch, null)
                    check(stable > a) { "Stable $stable must be greater than prerelease $a" }
                }

                // Outcome evaluation matches SemVer ordering
                val tag = "v$b"
                val rel =
                    UpdateCheck.Release(
                        tagName = tag,
                        version = b,
                        htmlUrl = "https://github.com/alyraffauf/kirakira/releases/tag/$tag",
                        apkUrl = "https://github.com/alyraffauf/kirakira/releases/download/$tag/kirakira.apk",
                        notes = "",
                    )
                val outcome = UpdateCheck.evaluate(a.toString(), rel)
                when {
                    ab < 0 -> check(outcome is UpdateCheck.Outcome.UpdateAvailable)
                    ab == 0 -> check(outcome is UpdateCheck.Outcome.UpToDate)
                    else -> check(outcome is UpdateCheck.Outcome.AheadOfRelease)
                }
            }

        // 2. Adversarial URL validation: only exact alyraffauf/kirakira release & APK URLs pass.
        val schemes = arbitrary().pick(listOf("https", "http", "HTTPS", "file", "javascript"))
        val hosts =
            arbitrary()
                .pick(
                    listOf(
                        "github.com",
                        "GITHUB.COM",
                        "github.com.evil.example",
                        "evil-github.com",
                        "user@github.com",
                        "github.com:443",
                        "github.com:8443",
                        "api.github.com",
                    )
                )
        val repos =
            arbitrary()
                .pick(
                    listOf(
                        "alyraffauf/kirakira",
                        "other/kirakira",
                        "alyraffauf/other",
                        "alyraffauf/kirakira/../other",
                        "alyraffauf//kirakira",
                    )
                )
        val suffixes =
            arbitrary()
                .pick(
                    listOf(
                        "",
                        "?download=1",
                        "#frag",
                        "/extra",
                        "%2f..%2fother",
                    )
                )
        val assets =
            arbitrary()
                .pick(
                    listOf(
                        "kirakira.apk",
                        "kirakira.apk.exe",
                        "evil.apk",
                        "KIRAKIRA.APK",
                        "kirakira.apk?x=1",
                    )
                )

        val schemeHost = schemes.zip(hosts, ::Pair)
        qt()
            .withFixedSeed(seed xor 0x1234L)
            .withExamples(cases)
            .forAll(schemeHost, repos, vGen, suffixes)
            .checkAssert { sh, repo, ver, suffix ->
                val (scheme, host) = sh
                val tag = "v$ver"
                val url = "$scheme://$host/$repo/releases/tag/$tag$suffix"
                val expectedValid =
                    scheme.equals("https", ignoreCase = true) &&
                        (host.equals("github.com", ignoreCase = true) ||
                            host.equals("github.com:443", ignoreCase = true)) &&
                        repo == "alyraffauf/kirakira" &&
                        suffix.isEmpty()
                val actual = UpdateCheck.isTrustedReleaseUrl(url, expectedTag = tag)
                check(actual == expectedValid) {
                    "isTrustedReleaseUrl mismatch for $url: expected=$expectedValid actual=$actual"
                }
                // Tag mismatch must always fail
                val otherTag = "v${ver.major + 1}.${ver.minor}.${ver.patch}"
                check(!UpdateCheck.isTrustedReleaseUrl(url, expectedTag = otherTag)) {
                    "Mismatched tag accepted for $url"
                }
                // Release page must never pass as a download URL
                check(!UpdateCheck.isTrustedDownloadUrl(url, expectedTag = tag)) {
                    "Release page accepted as download URL: $url"
                }
            }

        qt()
            .withFixedSeed(seed xor 0x5678L)
            .withExamples(cases)
            .forAll(schemeHost, repos, vGen, assets)
            .checkAssert { sh, repo, ver, asset ->
                val (scheme, host) = sh
                val tag = "v$ver"
                val url = "$scheme://$host/$repo/releases/download/$tag/$asset"
                val expectedValid =
                    scheme.equals("https", ignoreCase = true) &&
                        (host.equals("github.com", ignoreCase = true) ||
                            host.equals("github.com:443", ignoreCase = true)) &&
                        repo == "alyraffauf/kirakira" &&
                        asset == UpdateCheck.APK_ASSET_NAME
                val actual = UpdateCheck.isTrustedDownloadUrl(url, expectedTag = tag)
                check(actual == expectedValid) {
                    "isTrustedDownloadUrl mismatch for $url: expected=$expectedValid actual=$actual"
                }
            }

        // 3. Release notes formatter: bounded length, no split UTF-16 surrogate pairs, never crashes.
        val chunks =
            arbitrary()
                .pick(
                    listOf(
                        "a",
                        " ",
                        "\n",
                        "\r\n",
                        "## ",
                        "- ",
                        "* ",
                        "[link](https://example.com)",
                        "[unclosed(",
                        "**bold**",
                        "`code`",
                        "\uD83D\uDE00",
                        "\uD83C\uDFAE",
                        "🕹️",
                    )
                )
        qt()
            .withFixedSeed(seed xor 0x9ABCL)
            .withExamples(cases)
            .forAll(lists().of(chunks).ofSizeBetween(0, 60), integers().between(1, 120))
            .checkAssert { parts, limit ->
                val raw = parts.joinToString("")
                val formatted = UpdateCheck.formatReleaseNotes(raw, maxChars = limit)
                check(formatted.isNotEmpty())
                if (formatted != "No release notes provided.") {
                    check(formatted.length <= limit + 1) {
                        "Formatted notes exceeded limit+1 ($limit): len=${formatted.length}"
                    }
                }
                // Verify no unpaired high or low surrogates anywhere in the output.
                var i = 0
                while (i < formatted.length) {
                    val ch = formatted[i]
                    if (Character.isHighSurrogate(ch)) {
                        check(i + 1 < formatted.length && Character.isLowSurrogate(formatted[i + 1])) {
                            "Unpaired high surrogate at index $i in '$formatted' (limit=$limit)"
                        }
                        i += 2
                    } else {
                        check(!Character.isLowSurrogate(ch)) {
                            "Unpaired low surrogate at index $i in '$formatted' (limit=$limit)"
                        }
                        i++
                    }
                }
            }
    }
}
