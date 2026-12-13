package town.aly.kirakira

import java.nio.*
import java.nio.file.*
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.*

object HashTest {
    private fun iconOnNonSkippingStream() {
        val image = ByteArray(516)
        ByteBuffer.wrap(image)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x20, 512)
            .putInt(0x2c, 1)
            .putInt(0x30, 513)
            .putInt(0x3c, 1)
            .putInt(0x68, 515)
        image[515] = 7
        val stream = object : java.io.ByteArrayInputStream(image) {
            override fun skip(n: Long) = 0L
        }
        val digest = MessageDigest.getInstance("MD5")
        RomHash.read(Fixtures.DS, stream, image.size.toLong(), digest)
        val expected = MessageDigest.getInstance("MD5")
        expected.update(image, 0, 352)
        expected.update(byteArrayOf(0, 0, 7))
        check(digest.digest().contentEquals(expected.digest(ByteArray(2559)))) {
            "A zero-byte skip must not discard readable DS icon bytes"
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        iconOnNonSkippingStream()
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

            // Windows-style backslash hidden entry in a ZIP must be ignored.
            val winZip = temp.resolve("win.zip")
            val romBytes = ByteArray(128) { it.toByte() }
            ZipOutputStream(Files.newOutputStream(winZip)).use { out ->
                out.putNextEntry(ZipEntry("dir\\.hidden.gba"))
                out.write(byteArrayOf(1, 2, 3, 4))
                out.putNextEntry(ZipEntry("dir\\real.gba"))
                out.write(romBytes)
            }
            val expectedGba = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(romBytes))
            check(RomHash.compute(Fixtures.ADVANCE, winZip.toFile()) == expectedGba) {
                "Windows backslash hidden ZIP entry must be ignored"
            }

            // Past-EOF zero-sized DS segment must fail identically on raw and zipped images.
            val pastEof = ByteArray(512)
            ByteBuffer.wrap(pastEof)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x20, 512)
                .putInt(0x2c, 0)
                .putInt(0x30, 4096)
                .putInt(0x3c, 0)
            val pastRaw = temp.resolve("past.nds")
            val pastZip = temp.resolve("past.zip")
            Files.write(pastRaw, pastEof)
            ZipOutputStream(Files.newOutputStream(pastZip)).use { out ->
                out.putNextEntry(ZipEntry("past.nds"))
                out.write(pastEof)
            }
            for (file in arrayOf(pastRaw, pastZip)) {
                try {
                    RomHash.compute(Fixtures.DS, file.toFile())
                    throw AssertionError("Expected EOFException for past-EOF segment in $file")
                } catch (_: java.io.EOFException) {}
            }

            // Non-overlapping zero-sized ARM7 sharing offset with ARM9 must succeed.
            val shared = ByteArray(544)
            ByteBuffer.wrap(shared)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x20, 512)
                .putInt(0x2c, 16)
                .putInt(0x30, 512)
                .putInt(0x3c, 0)
            val sharedRaw = temp.resolve("shared.nds")
            Files.write(sharedRaw, shared)
            RomHash.compute(Fixtures.DS, sharedRaw.toFile())

            // Declared cartridge length shorter than the stream must fail rather than return a prefix digest.
            try {
                RomHash.read(
                    Fixtures.ADVANCE,
                    java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)),
                    3L,
                    MessageDigest.getInstance("MD5"),
                )
                throw AssertionError("Expected IOException for trailing bytes beyond declared size")
            } catch (_: java.io.IOException) {}
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
