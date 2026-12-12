package town.aly.kirakira

import java.nio.*
import java.nio.file.*
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.*

object HashTest {
    @JvmStatic
    fun main(args: Array<String>) {
        // Both programs are present, but the file ends before the optional icon.
        val image: ByteArray = ByteArray(520)
        ByteBuffer.wrap(image)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x20, 512)
            .putInt(0x2c, 4)
            .putInt(0x30, 516)
            .putInt(0x3c, 4)
            .putInt(0x68, 1024)
            .putInt(512, 9)
            .putInt(516, 7)
        val digest = MessageDigest.getInstance("MD5")
        digest.update(image, 0, 352)
        digest.update(image, 512, 8)
        val expected = HexFormat.of().formatHex(digest.digest(ByteArray(2560)))
        val temp = Files.createTempDirectory("ds-hash")
        val raw = temp.resolve("game.nds")
        val zip = temp.resolve("game.zip")
        try {
            Files.write(raw, image)
            ZipOutputStream(Files.newOutputStream(zip)).use { out ->
                out.putNextEntry(ZipEntry("game.nds"))
                out.write(image)
            }
            for (file in arrayOf(raw, zip)) {
                if (!(expected == RomHash.compute(Fixtures.DS, file.toFile()))) {
                    throw AssertionError("Expected zero-filled missing icon for " + file)
                }
            }
        } finally {
            Files.deleteIfExists(zip)
            Files.deleteIfExists(raw)
            Files.delete(temp)
        }
    }
}
