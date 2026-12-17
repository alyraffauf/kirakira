package town.aly.kirakira

import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

object AchievementsTest {
    private fun fullPrefs(): SharedPreferences {
        val lock = Any()
        val data = mutableMapOf<String, Any?>()
        fun newEditor(): SharedPreferences.Editor {
            val staged = mutableMapOf<String, Any?>()
            val removed = mutableSetOf<String>()
            var cleared = false
            return Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { editorProxy, method, args ->
                when (method.name) {
                    "putString",
                    "putBoolean",
                    "putInt",
                    "putLong" -> {
                        val key = args[0] as String
                        removed.remove(key)
                        staged[key] = args[1]
                        editorProxy
                    }
                    "remove" -> {
                        val key = args[0] as String
                        staged.remove(key)
                        removed.add(key)
                        editorProxy
                    }
                    "clear" -> {
                        staged.clear()
                        removed.clear()
                        cleared = true
                        editorProxy
                    }
                    "apply",
                    "commit" -> {
                        synchronized(lock) {
                            if (cleared) data.clear()
                            for (key in removed) data.remove(key)
                            data.putAll(staged)
                        }
                        if (method.name == "commit") true else null
                    }
                    else -> throw UnsupportedOperationException(method.name)
                }
            } as SharedPreferences.Editor
        }
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "edit" -> newEditor()
                else ->
                    synchronized(lock) {
                        when (method.name) {
                            "contains" -> data.containsKey(args[0] as String)
                            "getAll" -> LinkedHashMap(data)
                            "getString",
                            "getBoolean",
                            "getInt",
                            "getLong" -> data.getOrDefault(args[0] as String, args[1])
                            else -> throw UnsupportedOperationException(method.name)
                        }
                    }
            }
        } as SharedPreferences
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // Empty PHP array "Achievements": [] must not throw JSONException.
        val emptyPhp =
            JSONObject("""{"ID":42,"NumAchievements":0,"NumAwardedToUser":0,"Achievements":[]}""")
        val parsedEmpty = Achievements.parseBadgeList(emptyPhp)
        check(parsedEmpty.text.isEmpty() && parsedEmpty.awarded == 0 && parsedEmpty.total == 0)

        // Paginated duplicate GameID must not double-count total awards.
        val seen = linkedMapOf<Int, Int>()
        Achievements.collectCompletionPage(
            JSONArray("""[{"GameID":10,"NumAwarded":5}]"""),
            seen,
        )
        Achievements.collectCompletionPage(
            JSONArray("""[{"GameID":10,"NumAwarded":6},{"GameID":20,"NumAwarded":3}]"""),
            seen,
        )
        check(seen == mapOf(10 to 6, 20 to 3))
        check(seen.values.sum() == 9) { "Duplicate GameID double-counted: ${seen.values.sum()}" }

        // Backward clock jump must not lock out refreshes.
        val now = 1_000_000L
        check(Achievements.isFresh(now, now - 10_000L))
        check(!Achievements.isFresh(now, now - 400_000L))
        check(!Achievements.isFresh(now, now + 86_400_000L)) { "Future timestamp locked out refresh" }

        check(!Achievements.isFresh(Long.MIN_VALUE, Long.MAX_VALUE)) {
            "A future sync timestamp wrapped into a fresh result"
        }

        // Swapping a ROM while keeping games.size equal must change the library fingerprint.
        val a = Entry(Fixtures.ADVANCE, File("Alpha.gba"), emptyMap())
        val b = Entry(Fixtures.ADVANCE, File("Beta.gba"), emptyMap())
        check(Achievements.libraryFingerprint(listOf(a)) != Achievements.libraryFingerprint(listOf(b)))

        // Order-independence and resistance to String.hashCode() and length/mtime collisions.
        val ab = Achievements.libraryFingerprint(listOf(a, b))
        val ba = Achievements.libraryFingerprint(listOf(b, a))
        check(ab == ba) { "Library fingerprint must be order-independent" }
        val aaStamp = Achievements.RomStamp("gba/Aa.gba", 100L, 2000L)
        val bbStamp = Achievements.RomStamp("gba/BB.gba", 100L, 2000L)
        check(Achievements.fingerprint(listOf(aaStamp)) != Achievements.fingerprint(listOf(bbStamp))) {
            "Aa/BB hashCode collision in library fingerprint"
        }
        val shiftedA = Achievements.RomStamp("gba/Game.gba", 100L, 2000L)
        val shiftedB = Achievements.RomStamp("gba/Game.gba", 101L, 1969L)
        check(Achievements.fingerprint(listOf(shiftedA)) != Achievements.fingerprint(listOf(shiftedB))) {
            "Length+1 / mtime-31 collision in library fingerprint"
        }

        // Premature empty page must fail instead of returning partial progress.
        var pageCalls = 0
        try {
            Achievements.fetchCompletionProgress(
                fetchPage = { offset ->
                    pageCalls++
                    if (offset == 0L) {
                        JSONObject("""{"Total":3,"Results":[{"GameID":1,"NumAwarded":4}]}""")
                    } else {
                        JSONObject("""{"Total":3,"Results":[]}""")
                    }
                }
            )
            throw AssertionError("Expected IOException for premature empty completion page")
        } catch (_: java.io.IOException) {}
        check(pageCalls == 2)

        // Legitimate empty account (Total=0, Results=[]) succeeds with 0 total.
        val (emptySeen, emptyTotal) =
            Achievements.fetchCompletionProgress(
                fetchPage = { JSONObject("""{"Total":0,"Results":[]}""") }
            )
        check(emptySeen.isEmpty() && emptyTotal == 0)

        // Android JSON narrows 2^32 to 0, and truncates fractional counts.
        val invalid =
            listOf(
                "Total" to 4294967296L,
                "GameID" to 4294967297L,
                "NumAwarded" to 4294967296L,
                "NumAwarded" to 1.5,
            )
        for ((field, value) in invalid) {
            val response = JSONObject("""{"Total":1,"Results":[{"GameID":1,"NumAwarded":4}]}""")
            val target =
                if (field == "Total") response else response.getJSONArray("Results").getJSONObject(0)
            target.put(field, value)
            try {
                Achievements.fetchCompletionProgress(fetchPage = { response })
                error("Accepted invalid $field=$value as progress")
            } catch (_: java.io.IOException) {}
        }

        // Signed 32-bit overflow in total awards must fail rather than wrap negative.
        try {
            Achievements.fetchCompletionProgress(
                fetchPage = {
                    JSONObject(
                        """{"Total":2,"Results":[
                            {"GameID":1,"NumAwarded":2000000000},
                            {"GameID":2,"NumAwarded":2000000000}
                        ]}"""
                    )
                }
            )
            throw AssertionError("Expected IOException for total awards overflow")
        } catch (_: java.io.IOException) {}

        // Manual rehash must recompute hash even when path, length and mtime are unchanged.
        val tmpDir = java.nio.file.Files.createTempDirectory("kirakira-ra-hash").toFile()
        try {
            val rom = File(tmpDir, "Game.gba")
            rom.writeBytes(byteArrayOf(1, 2, 3))
            val mtime = rom.lastModified()
            val hashes = Preferences.create()
            val h1 = Achievements.resolveRomHash(Fixtures.ADVANCE, "gba/Game.gba", rom, hashes, false)
            check(h1 != null)
            rom.writeBytes(byteArrayOf(4, 5, 6))
            rom.setLastModified(mtime)
            val cached = Achievements.resolveRomHash(Fixtures.ADVANCE, "gba/Game.gba", rom, hashes, false)
            check(cached == h1)
            val rehashed = Achievements.resolveRomHash(Fixtures.ADVANCE, "gba/Game.gba", rom, hashes, true)
            check(rehashed != null && rehashed != h1) {
                "Manual rehash failed to invalidate obsolete cached hash"
            }
        } finally {
            tmpDir.deleteRecursively()
        }

        hardcoreAndCompletionTests()
        httpClassificationAndRetryAfterTests()
        catalogAndBadgeCacheTests()
        decoupledFreshnessTests()
        accountAndPruningTests()

        println("Achievements pagination, empty PHP array, clock and fingerprint checks passed")
    }

    private fun hardcoreAndCompletionTests() {
        val (details, total) =
            Achievements.fetchCompletionDetails(
                fetchPage = {
                    JSONObject(
                        """{"Total":3,"Results":[
                            {"GameID":1,"NumAwarded":10,"NumAwardedHardcore":10,"HighestAwardKind":"mastered"},
                            {"GameID":2,"NumAwarded":5,"NumAwardedHardcore":2,"HighestAwardKind":"beaten-hardcore"},
                            {"GameID":3,"NumAwarded":4,"HighestAwardKind":null}
                        ]}"""
                    )
                }
            )
        check(total == 19)
        check(details[1] == Achievements.GameProgress(10, 10, "mastered"))
        check(details[2] == Achievements.GameProgress(5, 2, "beaten-hardcore"))
        check(details[3] == Achievements.GameProgress(4, 0, ""))

        check(Achievements.formatProgress(Achievements.Score(5, 10)) == "5 / 10 earned")
        check(
            Achievements.formatProgress(Achievements.Score(5, 10, hardcore = 3)) ==
                "5 / 10 earned (3 HC)"
        )
        check(
            Achievements.formatProgress(Achievements.Score(10, 10, hardcore = 10, award = "mastered")) ==
                "10 / 10 earned  ·  Mastered"
        )
        check(
            Achievements.formatProgress(Achievements.Score(8, 10, hardcore = 0, award = "beaten-softcore")) ==
                "8 / 10 earned  ·  Beaten"
        )

        val response =
            JSONObject(
                """{
                    "NumAchievements": 3,
                    "NumAwardedToUser": 2,
                    "NumAwardedToUserHardcore": 1,
                    "HighestAwardKind": "beaten-hardcore",
                    "Achievements": {
                        "1": {"Title":"Locked One","Description":"Not yet","Points":5,"DateEarned":null,"DateEarnedHardcore":null},
                        "2": {"Title":"Soft One","Description":"Softcore clear","Points":1,"DateEarned":"2026-01-01","DateEarnedHardcore":null},
                        "3": {"Title":"Hard One","Description":"Hardcore clear","Points":25,"DateEarned":"2026-01-02","DateEarnedHardcore":"2026-01-02"}
                    }
                }"""
            )
        val parsed = Achievements.parseBadgeList(response)
        check(parsed.awarded == 2 && parsed.total == 3 && parsed.hardcore == 1)
        check(parsed.award == "beaten-hardcore")
        val sections = parsed.text.split("\n\n")
        check(sections.size == 4) { "Expected header + 3 badges, got ${sections.size}" }
        check(sections[0].contains("Beaten (Hardcore)") && sections[0].contains("1 hardcore"))
        check(sections[1].startsWith("✓  Hard One") && sections[1].contains("(Hardcore)"))
        check(sections[2].startsWith("✓  Soft One") && !sections[2].contains("(Hardcore)") && sections[2].contains("1 pt\n"))
        check(sections[3].startsWith("○  Locked One"))
    }

    private fun httpClassificationAndRetryAfterTests() {
        check(Achievements.classifyHttpStatus(200) == Achievements.HttpStatus.OK)
        check(Achievements.classifyHttpStatus(401) == Achievements.HttpStatus.DENIED)
        check(Achievements.classifyHttpStatus(403) == Achievements.HttpStatus.DENIED)
        check(Achievements.classifyHttpStatus(429) == Achievements.HttpStatus.LIMITED)
        check(Achievements.classifyHttpStatus(400) == Achievements.HttpStatus.UNAVAILABLE)
        check(Achievements.classifyHttpStatus(404) == Achievements.HttpStatus.UNAVAILABLE)
        check(Achievements.classifyHttpStatus(503) == Achievements.HttpStatus.UNAVAILABLE)

        check(Achievements.parseRetryAfterMs("30") == 30_000L)
        check(Achievements.parseRetryAfterMs(" 120 ") == 120_000L)
        check(Achievements.parseRetryAfterMs("999999") == 3_600_000L)
        check(Achievements.parseRetryAfterMs("0") == 60_000L)
        check(Achievements.parseRetryAfterMs("-5") == 60_000L)
        check(Achievements.parseRetryAfterMs(null) == 60_000L)
        check(Achievements.parseRetryAfterMs("not-a-date") == 60_000L)
        val baseMs = 1_767_225_600_000L // Thu, 01 Jan 2026 00:00:00 GMT
        check(Achievements.parseRetryAfterMs("Thu, 01 Jan 2026 00:00:45 GMT", baseMs) == 45_000L)

        check(
            Achievements.error(Account.KeystoreException(RuntimeException("expired"))) ==
                "RetroAchievements sign-in expired. Please sign in again."
        )
        check(Achievements.error(Achievements.Denied()).contains("username and Web API key"))
        check(Achievements.error(Achievements.Limited()).contains("busy"))
        val unavailableMsg = Achievements.error(Achievements.Unavailable(404))
        check(!unavailableMsg.contains("username") && unavailableMsg.contains("unavailable"))
        check(Achievements.connectError(Achievements.Unavailable(404)).contains("username"))
        check(Achievements.connectError(Achievements.Unavailable(503)).contains("connection"))
    }

    private fun catalogAndBadgeCacheTests() {
        val dir = Files.createTempDirectory("kirakira-ra-cache").toFile()
        try {
            val catalogFile = File(dir, "catalog-5.json")
            val now = 1_700_000_000_000L

            // Initial fetch writes atomically with no leftover .tmp files.
            var fetchCalls = 0
            val initial =
                Achievements.loadCatalog(catalogFile, now) {
                    fetchCalls++
                    """[{"ID":100,"NumAchievements":10,"Hashes":["abcd"]}]"""
                }
            check(fetchCalls == 1 && initial.length() == 1)
            check(dir.listFiles()?.none { it.name.endsWith(".tmp") } == true)

            // Fresh cache (<7d) avoids network.
            val cached =
                Achievements.loadCatalog(catalogFile, catalogFile.lastModified() + 1_000L) {
                    fetchCalls++
                    error("Should not fetch fresh catalog")
                }
            check(fetchCalls == 1 && cached.getJSONObject(0).getInt("ID") == 100)

            // Corrupted fresh cache triggers clean refetch.
            catalogFile.writeText("{corrupted-json", StandardCharsets.UTF_8)
            val recovered =
                Achievements.loadCatalog(catalogFile, catalogFile.lastModified() + 1_000L) {
                    fetchCalls++
                    """[{"ID":200,"NumAchievements":20,"Hashes":["ef01"]}]"""
                }
            check(fetchCalls == 2 && recovered.getJSONObject(0).getInt("ID") == 200)

            // Expired (>7d) catalog falls back to stale disk copy when offline.
            val staleNow = catalogFile.lastModified() + 10L * 86_400_000L
            val stale =
                Achievements.loadCatalog(catalogFile, staleNow) {
                    fetchCalls++
                    throw IOException("offline")
                }
            check(fetchCalls == 3 && stale.getJSONObject(0).getInt("ID") == 200)

            val saved = catalogFile.readText()
            for (bad in listOf("[null]", "[{}]", """[{"ID":1,"Hashes":[null]}]""",
                """[{"ID":2,"Hashes":["abc"]},null]""")) {
                val fallback = Achievements.loadCatalog(catalogFile, staleNow) { bad }
                check(fallback.getJSONObject(0).getInt("ID") == 200)
                check(catalogFile.readText() == saved)
            }
            catalogFile.writeText("[null]")
            val repaired = Achievements.loadCatalog(catalogFile, catalogFile.lastModified()) { saved }
            check(repaired.getJSONObject(0).getInt("ID") == 200)

            // Expired catalog must NOT hide Denied auth error.
            try {
                Achievements.loadCatalog(catalogFile, staleNow) {
                    throw Achievements.Denied()
                }
                throw AssertionError("Expected Denied to propagate past stale catalog")
            } catch (_: Achievements.Denied) {}

            // Offline badge cache round-trip and offline header.
            val badgeFile = File(dir, "badges/${Achievements.accountHash("Alice")}-42.json")
            val rawBadges =
                """{"NumAchievements":1,"NumAwardedToUser":1,"Achievements":{"1":{"Title":"Win","Description":"Beat boss","Points":10,"DateEarned":"2026-01-01"}}}"""
            writeAtomic(badgeFile, rawBadges.toByteArray(StandardCharsets.UTF_8))
            val badgeBytes = badgeFile.length().toInt()
            check(badgeFile.readCacheText(badgeBytes) == rawBadges)
            val oversized = runCatching { badgeFile.readCacheText(badgeBytes - 1) }.exceptionOrNull()
            check(oversized is IOException)
            val readBadges = Achievements.readCachedBadges(badgeFile)
            check(readBadges != null && readBadges.awarded == 1 && readBadges.total == 1)
            val offlineText = Achievements.formatOfflineBadges(readBadges.text)
            check(offlineText.startsWith("Showing cached achievements (offline)\n\n✓  Win"))

            // Corrupt badge cache returns null cleanly.
            badgeFile.writeText("not json", StandardCharsets.UTF_8)
            check(Achievements.readCachedBadges(badgeFile) == null)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun decoupledFreshnessTests() {
        val now = 1_000_000L
        // Progress succeeded 10s ago, catalog matching failed (matchTime == 0):
        // must retry matching WITHOUT re-fetching progress.
        val retryMatchOnly =
            Achievements.syncPlan(
                manual = false,
                nowMs = now,
                progressTime = now - 10_000L,
                matchTime = 0L,
                savedFingerprint = null,
                currentFingerprint = "fp1",
            )
        check(!retryMatchOnly.syncProgress && retryMatchOnly.matchLibrary)

        // Both fresh and fingerprint unchanged -> skip everything.
        val skipAll =
            Achievements.syncPlan(
                manual = false,
                nowMs = now,
                progressTime = now - 10_000L,
                matchTime = now - 10_000L,
                savedFingerprint = "fp1",
                currentFingerprint = "fp1",
            )
        check(!skipAll.syncProgress && !skipAll.matchLibrary)

        // Library changed while progress is still fresh -> match only.
        val libraryChanged =
            Achievements.syncPlan(
                manual = false,
                nowMs = now,
                progressTime = now - 10_000L,
                matchTime = now - 10_000L,
                savedFingerprint = "fp1",
                currentFingerprint = "fp2",
            )
        check(!libraryChanged.syncProgress && libraryChanged.matchLibrary)

        // Manual refresh runs both regardless of freshness.
        val manual =
            Achievements.syncPlan(
                manual = true,
                nowMs = now,
                progressTime = now - 1_000L,
                matchTime = now - 1_000L,
                savedFingerprint = "fp1",
                currentFingerprint = "fp1",
            )
        check(manual.syncProgress && manual.matchLibrary)
    }

    private fun accountAndPruningTests() {
        val prefs = fullPrefs()
        val account =
            Account(
                prefs,
                encryptor = { value -> byteArrayOf(1, 2, 3, 4) to value.toByteArray(StandardCharsets.UTF_8) },
                decryptor = { _, encoded -> String(encoded, StandardCharsets.UTF_8) },
            )
        check(account.snapshot() == null)
        account.applySave(account.prepareSave("alice", "secret-key-123"))
        check(account.snapshot() == Account.Credentials("alice", "secret-key-123"))
        account.clear()
        check(account.snapshot() == null)

        // Keystore / GCM failure surfaces Account.KeystoreException.
        val failingAccount =
            Account(
                prefs,
                encryptor = { value -> byteArrayOf(1, 2, 3, 4) to value.toByteArray(StandardCharsets.UTF_8) },
                decryptor = { _, _ -> throw GeneralSecurityException("key invalidated") },
            )
        failingAccount.applySave(failingAccount.prepareSave("alice", "secret"))
        try {
            failingAccount.snapshot()
            throw AssertionError("Expected KeystoreException on decrypt failure")
        } catch (_: Account.KeystoreException) {}

        // Concurrent snapshot() vs clear()/save() must never observe partial credentials.
        val concurrentPrefs = fullPrefs()
        val concurrentAccount =
            Account(
                concurrentPrefs,
                encryptor = { value -> byteArrayOf(9, 8, 7) to value.toByteArray(StandardCharsets.UTF_8) },
                decryptor = { _, encoded -> String(encoded, StandardCharsets.UTF_8) },
            )
        val failure = AtomicReference<Throwable?>()
        val start = CountDownLatch(1)
        val writer =
            Thread {
                start.await()
                try {
                    for (i in 0 until 200) {
                        concurrentAccount.applySave(
                            concurrentAccount.prepareSave("user$i", "key$i")
                        )
                        if (i % 3 == 0) concurrentAccount.clear()
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        val reader =
            Thread {
                start.await()
                try {
                    for (i in 0 until 400) {
                        val snap = concurrentAccount.snapshot()
                        if (snap != null) {
                            val suffix = snap.username.removePrefix("user")
                            check(snap.apiKey == "key$suffix") {
                                "Mismatched credentials snapshot: $snap"
                            }
                        }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        writer.start()
        reader.start()
        start.countDown()
        writer.join()
        reader.join()
        failure.get()?.let { throw AssertionError("Concurrent Account race", it) }

        // Prune obsolete hashes and ids entries while preserving active games & metadata.
        val tmpDir = Files.createTempDirectory("kirakira-ra-prune").toFile()
        try {
            val activeRom = File(tmpDir, "Active.gba").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val activeEntry = Entry(Fixtures.ADVANCE, activeRom, emptyMap())
            val activeStamp = "${activeEntry.key}/${activeRom.length()}/${activeRom.lastModified()}"

            val hashes = fullPrefs()
            hashes.edit()
                .putString(activeStamp, "hash-active")
                .putString("${activeEntry.key}/999/123", "hash-stale-mtime")
                .putString("gba/Removed.gba/10/20", "hash-removed")
                .apply()

            val ids = fullPrefs()
            ids.edit()
                .putString("fingerprint", "fp-current")
                .putLong("matchTime", 12345L)
                .putInt(activeEntry.key, 501)
                .putInt("total/501", 30)
                .putInt("gba/Removed.gba", 999)
                .putInt("total/999", 40)
                .putInt("total/888", 12)
                .apply()

            val prune = Achievements.prepareCachePrune(listOf(activeEntry), hashes, ids)
            check(hashes.contains("gba/Removed.gba/10/20") && ids.contains("total/999")) {
                "A superseded refresh must be discardable before cache edits are published"
            }
            activeRom.delete()
            prune()

            check(hashes.all.keys == setOf(activeStamp)) {
                "Unexpected remaining hash keys: ${hashes.all.keys}"
            }
            check(ids.all.keys == setOf("fingerprint", "matchTime", activeEntry.key, "total/501")) {
                "Unexpected remaining id keys: ${ids.all.keys}"
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
