package town.aly.kirakira

import java.io.*
import java.nio.*
import java.nio.file.*
import java.security.*
import java.util.*
import java.util.zip.*
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

class HashProperties private constructor(private val dir: Path) {
    companion object {
        fun run(seed: Long, cases: Int) {
            val dir = Files.createTempDirectory("rom-hash")
            try {
                val hashes = HashProperties(dir)
                // Each example writes several files. Shrink sizes and seeds instead of byte arrays.
                val theory = qt().withFixedSeed(seed).withExamples(maxOf(1, minOf(200, cases / 10)))
                val data = integers().all()
                val size =
                    arbitrary()
                        .pick(
                            1,
                            15,
                            16,
                            17,
                            511,
                            512,
                            513,
                            8191,
                            8192,
                            8193,
                            24576,
                            32767,
                            32768,
                            32769,
                            65519,
                            65520,
                            65521,
                            65535,
                            65536,
                            65537,
                        )
                theory
                    .forAll(
                        size,
                        data,
                        arbitrary().pick(Fixtures.ADVANCE, Fixtures.GAME_BOY, Fixtures.COLOR),
                    )
                    .checkAssert(hashes::cartridges)
                theory
                    .forAll(arbitrary().pick(1, 2, 16383, 16384, 16385, 32769), data)
                    .checkAssert(hashes::n64)
                theory
                    .forAll(
                        arbitrary().pick("97", "79", "97I", "79I", "9I7", "7I9", "I97", "I79"),
                        arbitrary().pick(-1, 0, 1, 2559, 2560, 2561),
                        booleans().all(),
                        data,
                    )
                    .checkAssert(hashes::ds)
                hashes.both(Fixtures.ADVANCE, "gba", ByteArray(0), null)
                for (games in listOf(0, 2, 3)) {
                    hashes.check(
                        Fixtures.ADVANCE,
                        hashes.archive("gba", byteArrayOf(1), games),
                        null,
                    )
                }
            } finally {
                Files.newDirectoryStream(dir).use { files ->
                    for (file in files) {
                        Files.delete(file)
                    }
                }
                Files.delete(dir)
            }
        }
    }

    private fun cartridges(size: Int, seed: Int, plain: Platform) {
        val random = Random(seed.toLong())
        val payload = bytes(random, size)
        both(plain, plain.folder, payload, md5(payload))
        val header = bytes(random, 16)
        header[0] = 'N'.code.toByte()
        header[1] = 'E'.code.toByte()
        header[2] = 'S'.code.toByte()
        header[3] = 26
        both(Fixtures.NES, "nes", join(header, payload), md5(payload))
        if (size <= 16) {
            val shortImage = Arrays.copyOf(header, size)
            both(Fixtures.NES, "nes", shortImage, (if (size < 16) md5(shortImage) else md5()))
        }
        header[3] = 25
        val nearMiss = join(header, payload)
        both(Fixtures.NES, "nes", nearMiss, md5(nearMiss))
        // A copier prefix is meaningful only in front of whole 8 KiB banks.
        val prefixed = join(bytes(random, 512), payload)
        both(Fixtures.SNES, "smc", prefixed, md5((if (size % 8192 == 0) payload else prefixed)))
    }

    private fun n64(words: Int, seed: Int) {
        val big = bytes(Random(seed.toLong()), words * 4)
        ByteBuffer.wrap(big).putInt(0x80371240.toInt())
        val expected = md5(big)
        both(Fixtures.N64, "z64", big, expected)
        // Encode the same numeric values in little endian units of two different widths.
        val little = ByteBuffer.allocate(big.size).order(ByteOrder.LITTLE_ENDIAN)
        little.asShortBuffer().put(ByteBuffer.wrap(big).asShortBuffer())
        both(Fixtures.N64, "v64", little.array(), expected)
        little.asIntBuffer().put(ByteBuffer.wrap(big).asIntBuffer())
        both(Fixtures.N64, "n64", little.array(), expected)
        both(Fixtures.N64, "n64", Arrays.copyOf(little.array(), big.size - 1), null)
        val invalid = big.copyOf()
        invalid[0] = 0x12
        both(Fixtures.N64, "z64", invalid, null)
    }

    // Build the image in physical order. Assemble the oracle from the original logical parts.
    private fun ds(order: String, iconBytes: Int, wrapped: Boolean, seed: Int) {
        var iconBytes = iconBytes
        val random = Random(seed.toLong())
        val arm9 = bytes(random, 1 + random.nextInt(1024))
        val arm7 = bytes(random, 1 + random.nextInt(512))
        val icon = bytes(random, 2561)
        val header = ByteBuffer.wrap(bytes(random, 512)).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(0x2c, arm9.size).putInt(0x3c, arm7.size).putInt(0x68, 0)
        val body = ByteArrayOutputStream()
        for (part in order.toCharArray()) {
            body.writeBytes(bytes(random, random.nextInt(32)))
            val offset = 512 + body.size()
            when (part) {
                '9' -> {
                    header.putInt(0x20, offset)
                    body.writeBytes(arm9)
                }
                '7' -> {
                    header.putInt(0x30, offset)
                    body.writeBytes(arm7)
                }
                'I' -> {
                    // Only a trailing icon can be truncated. -1 places it one byte past EOF.
                    if (!order.endsWith("I")) {
                        iconBytes = 2560
                    }
                    header.putInt(0x68, offset + ((if (iconBytes < 0) 1 else 0)))
                    body.write(icon, 0, maxOf(0, iconBytes))
                }
            }
        }
        if (!order.contains("I")) {
            iconBytes = 0
        }
        val padded: ByteArray = ByteArray(2560)
        System.arraycopy(icon, 0, padded, 0, minOf(padded.size, maxOf(0, iconBytes)))
        val expected = md5(Arrays.copyOf(header.array(), 352), arm9, arm7, padded)
        var prefix: ByteArray = ByteArray(0)
        if (wrapped) {
            prefix = bytes(random, 512)
            ByteBuffer.wrap(prefix)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0, 0xea00002e.toInt())
                .putInt(0xb0, 0x00964644)
        }
        val image = join(prefix, header.array(), body.toByteArray())
        both(Fixtures.DS, "nds", image, expected)
        if (!order.endsWith("I")) {
            both(Fixtures.DS, "nds", Arrays.copyOf(image, image.size - 1), null)
        } else {
            // Move ARM7 onto ARM9 while retaining the original file length and program sizes.
            header.putInt(0x30, header.getInt(0x20))
            both(Fixtures.DS, "nds", join(prefix, header.array(), body.toByteArray()), null)
        }
    }

    private fun bytes(random: Random, size: Int): ByteArray {
        val bytes: ByteArray = ByteArray(size)
        random.nextBytes(bytes)
        return bytes
    }

    private fun join(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) {
            out.writeBytes(part)
        }
        return out.toByteArray()
    }

    private fun md5(vararg parts: ByteArray): String {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(join(*parts)))
        } catch (e: NoSuchAlgorithmException) {
            throw AssertionError(e)
        }
    }

    private fun archive(extension: String, image: ByteArray, games: Int): Path {
        val zip = dir.resolve("game.ZiP")
        ZipOutputStream(Files.newOutputStream(zip)).use { out ->
            out.setLevel(Deflater.BEST_SPEED)
            for (name in
                listOf(
                    "readme.txt",
                    (if ((extension == "nds")) "ignored.gba" else "ignored.nds"),
                    "other.zip",
                    "dir/.hidden." + extension,
                    "folder." + extension + "/",
                )) {
                out.putNextEntry(ZipEntry(name))
            }
            for (i in 0 until games) {
                out.putNextEntry(
                    ZipEntry("folder/Game" + i + "." + extension.uppercase(Locale.ROOT))
                )
                out.write(image)
            }
        }
        return zip
    }

    private fun both(system: Platform, extension: String, image: ByteArray, expected: String?) {
        try {
            check(system, Files.write(dir.resolve("game." + extension), image), expected)
            check(system, archive(extension, image, 1), expected)
        } catch (e: IOException) {
            throw UncheckedIOException(e)
        }
    }

    // A null expectation requires IOException, the signal Achievements.match uses to skip a game.
    private fun check(system: Platform, file: Path, expected: String?) {
        val label = "$system ${file.fileName}"
        try {
            val actual = RomHash.compute(system, file.toFile())
            if (actual != expected) {
                throw AssertionError(label + " expected " + expected + ", got " + actual)
            }
        } catch (e: IOException) {
            if (expected != null) {
                throw AssertionError(label, e)
            }
        }
    }
}
