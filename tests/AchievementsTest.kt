package town.aly.kirakira

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

object AchievementsTest {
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

        println("Achievements pagination, empty PHP array, clock and fingerprint checks passed")
    }
}
