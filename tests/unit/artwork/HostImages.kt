package town.aly.kirakira

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Host tests have Android SDK stubs. Supply only the bitmap operations from the JDK. */
internal object HostImages {
    fun png(pixels: IntArray, width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, width, height, pixels, 0, width)
        val output = ByteArrayOutputStream()
        check(ImageIO.write(image, "png", output))
        return output.toByteArray()
    }

    fun encodeIcon(pixels: IntArray): ByteArray {
        val size = EmbeddedArt.NDS_UPSCALED_SIZE
        val source = EmbeddedArt.NDS_ICON_SIZE
        val scale = size / source
        val scaled = IntArray(size * size) { i -> pixels[(i / size / scale) * source + i % size / scale] }
        return png(scaled, size, size)
    }

    fun mime(bytes: ByteArray): String? {
        // The JDK has no WebP codec. Let the production length check handle short RIFF files.
        if (bytes.size >= 12 && bytes.decodeToString(0, 4) == "RIFF" &&
            bytes.decodeToString(8, 12) == "WEBP") return "image/webp"
        ImageIO.createImageInputStream(bytes.inputStream()).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.input = input
                reader.read(0)
                return reader.originatingProvider.getMIMETypes().first()
            } finally {
                reader.dispose()
            }
        }
    }
}
