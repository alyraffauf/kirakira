package town.aly.kirakira

import java.awt.image.BufferedImage
import java.io.File
import java.io.FileInputStream
import javax.imageio.ImageIO
import org.json.JSONArray

object PortraitTest {
    private fun readLosslessWebpSize(file: File): Pair<Int, Int> {
        val header = ByteArray(25)
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read < 0) break
                offset += read
            }
            check(offset == header.size) { "Truncated WebP header in ${file.name}" }
        }
        check(
            String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(header, 8, 4, Charsets.US_ASCII) == "WEBP" &&
                String(header, 12, 4, Charsets.US_ASCII) == "VP8L" &&
                (header[20].toInt() and 0xff) == 0x2f
        ) { "Expected lossless VP8L WebP in ${file.name}" }
        val bits =
            (header[21].toInt() and 0xff) or
                ((header[22].toInt() and 0xff) shl 8) or
                ((header[23].toInt() and 0xff) shl 16) or
                ((header[24].toInt() and 0xff) shl 24)
        val width = (bits and 0x3fff) + 1
        val height = ((bits ushr 14) and 0x3fff) + 1
        return width to height
    }

    private fun hasDwebp(): Boolean =
        try {
            ProcessBuilder("dwebp", "-version").redirectErrorStream(true).start().waitFor() == 0
        } catch (_: Exception) {
            false
        }

    private fun decodeWebp(file: File, workDir: File): BufferedImage {
        val png = File(workDir, "${file.nameWithoutExtension}.png")
        val exit =
            ProcessBuilder("dwebp", "-quiet", file.absolutePath, "-o", png.absolutePath)
                .redirectErrorStream(true)
                .start()
                .waitFor()
        check(exit == 0) { "dwebp failed for ${file.name}" }
        return checkNotNull(ImageIO.read(png)) { "Could not decode ${file.name}" }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val workDir = File(args[0], "portraits").apply { mkdirs() }
        val assets = File("assets/systems")
        val sources = File("art/systems")
        val catalog = JSONArray(assets.resolve("catalog.json").readText())
        val ids = mutableSetOf<String>()
        val canDecodePixels = hasDwebp()
        for (i in 0 until catalog.length()) {
            val id = catalog.getJSONObject(i).getString("id")
            check(ids.add(id)) { "Duplicate system portrait $id" }
            val webp = assets.resolve("$id.webp")
            val (width, height) = readLosslessWebpSize(webp)
            check(width == height && width > 0) { "$id is ${width}x${height}" }
            if (canDecodePixels) {
                val image = decodeWebp(webp, workDir)
                val size = image.height
                check(size == image.width && size == width)
                fun ink(y: Int) = (0 until size).any { x -> image.getRGB(x, y) ushr 24 > 0 }
                val top = (0 until size).first(::ink)
                val bottom = (size - 1 downTo top).first(::ink) + 1
                val radius = Glyphs.radius(size, top, bottom)
                // Leave space between the silhouette and the label on a 320-unit tile.
                val last = 119f + radius * (2f * bottom / size - 1f)
                check(last <= 197.01f && radius > 0) { "$id reaches y=$last" }
            }
        }
        // Verify portraitLayout keeps icon placement exact and includes shadow + offset margin.
        val layout =
            Glyphs.portraitLayout(
                iconWidth = 200,
                iconHeight = 200,
                radius = 84f,
                offsetX = -6,
                offsetY = -6,
                alphaWidth = 212,
                alphaHeight = 212,
            )
        val sx = (2f * 84f) / 200f
        check(layout.width == 212 && layout.height >= 212)
        check(layout.iconX == 6 && layout.iconY == 4)
        check(kotlin.math.abs((layout.drawLeft + layout.iconX * sx) - (-84f)) < 1e-4f)
        check(kotlin.math.abs((layout.drawTop + layout.iconY * sx) - (-84f)) < 1e-4f)
        check(kotlin.math.abs((layout.drawTop + layout.shadowY * sx) - (-84f - 6 * sx + 2.2f)) < 1e-4f)

        for ((directory, extension) in listOf(sources to "svg", assets to "webp")) {
            val files = directory.listFiles().orEmpty()
                .filter { it.isFile && it.extension == extension }
                .map { it.nameWithoutExtension }
                .toSet()
            check(files == ids) {
                "$directory differs from catalog. Missing ${ids - files}, extra ${files - ids}"
            }
        }
        val strayPngs =
            (assets.listFiles().orEmpty().toList() + File("assets/glyphs").listFiles().orEmpty().toList())
                .filter { it.isFile && it.extension == "png" }
        check(strayPngs.isEmpty()) { "Unexpected PNG assets: ${strayPngs.map { it.path }}" }
        println(
            "${ids.size} lossless WebP system portraits verified" +
                if (canDecodePixels) " (including silhouette bounds)" else " (header + layout)"
        )
    }
}
