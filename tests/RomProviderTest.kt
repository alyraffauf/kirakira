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
        for (path in listOf(other, link, root, root.resolve("missing.disc"))) {
            try {
                gameFile(root.toFile(), path.toString())
                error("Expected an existing game inside the active library")
            } catch (_: FileNotFoundException) {}
        }
    }
}
