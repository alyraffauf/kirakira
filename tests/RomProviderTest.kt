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
    }
}
