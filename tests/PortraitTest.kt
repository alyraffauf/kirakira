package town.aly.kirakira

import java.io.File
import javax.imageio.ImageIO
import org.json.JSONArray

object PortraitTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val assets = File("assets/systems")
        val catalog = JSONArray(assets.resolve("catalog.json").readText())
        val ids = mutableSetOf<String>()
        for (i in 0 until catalog.length()) {
            val id = catalog.getJSONObject(i).getString("id")
            check(ids.add(id)) { "Duplicate system portrait $id" }
            check(File("art/systems/$id.svg").isFile)
            val image = ImageIO.read(assets.resolve("$id.png"))
            val size = image.height
            check(size == image.width)
            fun ink(y: Int) = (0 until size).any { x -> image.getRGB(x, y) ushr 24 > 0 }
            val top = (0 until size).first(::ink)
            val bottom = (size - 1 downTo top).first(::ink) + 1
            val radius = Glyphs.radius(size, top, bottom)
            // Leave space between the silhouette and the label on a 320-unit tile.
            val last = 119f + radius * (2f * bottom / size - 1f)
            check(last <= 197.01f && radius > 0) { "$id reaches y=$last" }
        }
        check(
            ids ==
                assets
                    .listFiles()
                    .orEmpty()
                    .filter { it.extension == "png" }
                    .map { it.nameWithoutExtension }
                    .toSet()
        )
        println("${ids.size} system portraits fit above their labels")
    }
}
