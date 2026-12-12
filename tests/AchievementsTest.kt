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

        // Swapping a ROM while keeping games.size equal must change the library fingerprint.
        val a = Entry(Fixtures.ADVANCE, File("Alpha.gba"), emptyMap())
        val b = Entry(Fixtures.ADVANCE, File("Beta.gba"), emptyMap())
        check(Achievements.libraryFingerprint(listOf(a)) != Achievements.libraryFingerprint(listOf(b)))

        println("Achievements pagination, empty PHP array, clock and fingerprint checks passed")
    }
}
