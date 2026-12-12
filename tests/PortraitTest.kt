package town.aly.kirakira

import java.io.File
import javax.imageio.ImageIO
import org.json.JSONArray

object PortraitTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val assets = File("assets/systems")
        val sources = File("art/systems")
        val catalog = JSONArray(assets.resolve("catalog.json").readText())
        val ids = mutableSetOf<String>()
        for (i in 0 until catalog.length()) {
            val id = catalog.getJSONObject(i).getString("id")
            check(ids.add(id)) { "Duplicate system portrait $id" }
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
        for ((directory, extension) in listOf(sources to "svg", assets to "png")) {
            val files = directory.listFiles().orEmpty()
                .filter { it.isFile && it.extension == extension }
                .map { it.nameWithoutExtension }
                .toSet()
            check(files == ids) {
                "$directory differs from catalog. Missing ${ids - files}, extra ${files - ids}"
            }
        }
        println("${ids.size} system portraits fit above their labels")
    }
}
