package town.aly.kirakira

import java.io.File

/** Use the same offline profiles a device gets without the ES-DE APK. */
object Fixtures {
    fun catalog() =
        SystemCatalog(
            File("assets/standalone.json").readText(),
            File("assets/systems/catalog.json").readText(),
            File("assets/systems/aliases.json").readText(),
        )

    private val systems = catalog().systems
    val THREE_DS = systems.getValue("n3ds")
    val DS = systems.getValue("nds")
    val ADVANCE = systems.getValue("gba")
    val COLOR = systems.getValue("gbc")
    val GAME_BOY = systems.getValue("gb")
    val N64 = systems.getValue("n64")
    val SNES = systems.getValue("snes")
    val NES = systems.getValue("nes")

    fun values() = systems.values
}
