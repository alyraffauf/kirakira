package town.aly.kirakira

import java.io.FileNotFoundException
import java.nio.file.Files

object RomProviderTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val sd = Files.createTempDirectory("library")
        val root = Files.createDirectories(sd.resolve("roms"))
        val nested = Files.createDirectories(root.resolve("example/multi disc"))
        val game = Files.createFile(nested.resolve("Game #2 (50%).disc"))
        check(gameFile(root.toFile(), game.toString()) == game.toFile().canonicalFile)
        val other =
            Files.createFile(Files.createDirectory(sd.resolve("roms-old")).resolve(game.fileName))
        val link = Files.createSymbolicLink(nested.resolve("external.disc"), other)
        for (path in listOf(
            other.toString(),
            link.toString(),
            root.toString(),
            root.resolve("missing.disc").toString(),
            "$nested/Bad\u0000.disc",
            "$nested/" + "a".repeat(5000),
        )) {
            try {
                gameFile(root.toFile(), path)
                error("Expected FileNotFoundException for $path")
            } catch (_: FileNotFoundException) {}
        }

        // Root caching avoids repeated StorageManager enumeration while invalidating when root moves/disappears.
        RomProvider.clearCache()
        var lookups = 0
        val first = RomProvider.resolvePath(game.toString()) { lookups++; root.toFile() }
        val second = RomProvider.resolvePath(game.toString()) { lookups++; root.toFile() }
        check(first == game.toFile().canonicalFile && second == first)
        check(lookups == 1) { "Expected cached root lookup count 1, got $lookups" }

        // Switching to a new library root refreshes the cache instead of staying stuck on stale root.
        val movedRoot = Files.createDirectories(sd.resolve("roms-new"))
        val movedGame = Files.createFile(Files.createDirectories(movedRoot.resolve("gba")).resolve("Moved.gba"))
        val third = RomProvider.resolvePath(movedGame.toString()) { lookups++; movedRoot.toFile() }
        check(third == movedGame.toFile().canonicalFile && lookups == 2) {
            "Expected root cache refresh on new root, lookups=$lookups"
        }
        val fourth = RomProvider.resolvePath(movedGame.toString()) { lookups++; movedRoot.toFile() }
        check(fourth == third && lookups == 2) { "Expected new root to stay cached, lookups=$lookups" }

        // Multi-root resolution serves games from both primary and extra roots and drops removed roots on clearCache.
        RomProvider.clearCache()
        var multiLookups = 0
        val bothRoots = listOf(root.toFile(), movedRoot.toFile())
        val fromPrimary = RomProvider.resolvePathInRoots(game.toString()) { multiLookups++; bothRoots }
        val fromExtra = RomProvider.resolvePathInRoots(movedGame.toString()) { multiLookups++; bothRoots }
        check(fromPrimary == game.toFile().canonicalFile)
        check(fromExtra == movedGame.toFile().canonicalFile)
        check(multiLookups == 1) { "Expected cached multi-root lookup count 1, got $multiLookups" }
        RomProvider.clearCache()
        var rejectedRemoved = false
        try {
            RomProvider.resolvePathInRoots(movedGame.toString()) { listOf(root.toFile()) }
        } catch (_: FileNotFoundException) {
            rejectedRemoved = true
        }
        check(rejectedRemoved) { "Expected removed extra root to be rejected after clearCache" }
        RomProvider.clearCache()
    }
}
