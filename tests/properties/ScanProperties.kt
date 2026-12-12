package town.aly.kirakira

import java.nio.file.*
import java.util.*
import kotlin.io.path.writeText
import org.kxml2.io.KXmlParser

/** Check every combination of sibling records, XML order and primary artwork type. */
object ScanProperties {
    private enum class Record {
        MISSING,
        HIDDEN,
        NORMAL,
        STARRED,
    }

    private enum class Cover {
        ABSENT,
        DIRECTORY,
        FILE,
    }

    private const val STEM = "Game & Co. (2)"

    private const val XML_STEM = "Game &amp; Co. (2)"

    fun run() {
        val root = Files.createTempDirectory("scan")
        val roms = Files.createDirectories(root.resolve("roms/gba"))
        for (ext in listOf("gba", "zip", "sav", "srm")) {
            Files.createFile(roms.resolve(STEM + "." + ext))
        }
        Files.createDirectory(roms.resolve("Empty.gba"))
        Files.createFile(roms.resolve(".partial.gba"))
        val xml =
            Files.createDirectories(root.resolve("ES-DE/gamelists/gba")).resolve("gamelist.xml")
        val media = root.resolve("ES-DE/downloaded_media/gba")
        val primary = Files.createDirectories(media.resolve("covers")).resolve(STEM + ".PNG")
        val fallback =
            Files.createFile(
                Files.createDirectories(media.resolve("miximages")).resolve(STEM + ".jpg")
            )
        for (cover in Cover.entries) {
            Files.deleteIfExists(primary)
            if (cover == Cover.DIRECTORY) {
                Files.createDirectory(primary)
            }
            if (cover == Cover.FILE) {
                Files.createFile(primary)
            }
            for (raw in Record.entries) {
                for (zip in Record.entries) {
                    for (reverse in listOf(false, true)) {
                        val rows = record("gba", raw) + record("zip", zip)
                        val others =
                            record("sav", Record.HIDDEN) +
                                record("gba", Record.HIDDEN).replace("./", "./nested/")
                        xml.writeText(
                            "<alternativeEmulator/><gameList>" +
                                ((if (reverse) others + rows else rows + others)) +
                                "</gameList>"
                        )
                        val library =
                            Library(
                                root.resolve("roms").toFile(),
                                root.toFile(),
                                Preferences.create(),
                                ::KXmlParser,
                                Fixtures.catalog(),
                            )
                        try {
                            check(
                                library,
                                raw,
                                zip,
                                (if (cover == Cover.FILE) primary else fallback),
                            )
                        } catch (failure: AssertionError) {
                            throw AssertionError(
                                listOf(raw, zip, cover, reverse).toString(),
                                failure,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun record(ext: String, state: Record): String {
        if (state == Record.MISSING) {
            return ""
        }
        return """
        <game><path>./%s.%s</path><name>Label &amp; %s</name>
        <hidden>%s</hidden><favorite>%s</favorite></game>
        """
            .format(XML_STEM, ext, ext, state == Record.HIDDEN, state == Record.STARRED)
    }

    private fun check(library: Library, raw: Record, zip: Record, chosen: Path) {
        if (!library.warnings.isEmpty()) {
            throw AssertionError(library.warnings)
        }
        val expected: MutableMap<String, Record> = HashMap(mapOf("gba" to raw, "zip" to zip))
        expected.values.removeIf({ s -> s == Record.HIDDEN })
        if (library.systems.size != ((if (expected.isEmpty()) 0 else 1))) {
            throw AssertionError("system visibility")
        }
        for (entry in library.games) {
            val ext = entry.key.substring(entry.key.lastIndexOf('.') + 1)
            val state = expected.remove(ext)
            if (state == null || !(entry.key == "gba/" + STEM + "." + ext)) {
                throw AssertionError(entry.key)
            }
            val name = (if (state == Record.MISSING) STEM else "Label & " + ext)
            if (entry.title != name || entry.favorite != (state == Record.STARRED)) {
                throw AssertionError(entry.key + " inherited unrelated metadata")
            }
            if (!(chosen.toFile() == entry.cover)) {
                throw AssertionError("wrong cover: " + entry.cover)
            }
        }
        if (expected.isNotEmpty()) {
            throw AssertionError("missing entries " + expected)
        }
    }
}
