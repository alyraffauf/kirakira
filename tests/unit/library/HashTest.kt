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

            headerVariants(temp)
            snesEightKibCopierHeader(temp)
            n64ByteOrderValidation()
            unknownEntrySizeStreaming()
            canonicalSystemsAndCartridgeHashers(temp)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    private fun md5Hex(data: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data))

    private fun platform(folder: String, extensions: String): Platform =
        Platform(folder, folder.uppercase(), folder, extensions, emptyMap(), Fixtures.catalog())

    private fun headerVariants(temp: Path) {
        // Generated with rc_hash_generate at rcheevos 1376722 for both header variants.
        val payload = ByteArray(128 * 1024) { (it * 37).toByte() }
        val expected = "4fb7136e9b466db99636c72207adc6f1"
        val lynx = ByteArray(64).apply {
            "LYNX".toByteArray().copyInto(this)
            this[5] = 2
            this[8] = 1
        }
        for ((folder, header) in listOf("pcengine" to ByteArray(512), "tg16" to ByteArray(512),
            "atarilynx" to lynx, "lynx" to lynx)) {
            val system = platform(folder, "bin")
            for (data in listOf(payload, header + payload)) {
                for (size in listOf(-1L, data.size.toLong())) {
                    val digest = MessageDigest.getInstance("MD5")
                    RomHash.read(system, data.inputStream(), size, digest)
                    check(HexFormat.of().formatHex(digest.digest()) == expected) { "$folder size=$size" }
                }
            }
            val file = temp.resolve("$folder.bin").toFile().apply { writeBytes(header + payload) }
            val entry = Entry(system, file, emptyMap())
            val old = "${entry.key}/${file.length()}/${file.lastModified()}"
            val prefs = Preferences.create()
            prefs.edit().putString(old, "obsolete").apply()
            check(Achievements.resolveRomHash(system, entry.key, file, prefs, false) == expected)
            Achievements.prepareCachePrune(listOf(entry), prefs, Preferences.create())()
            check(prefs.all.values.toList() == listOf(expected))
        }
    }

    private fun snesEightKibCopierHeader(temp: Path) {
        val header = ByteArray(512) { (it and 0xff).toByte() }
        // 24 KiB is divisible by 8 KiB (0x2000) but not by 32 KiB (0x8000).
        val payload24k = ByteArray(24 * 1024) { ((it * 7) and 0xff).toByte() }
        val headered24k = header + payload24k
        val raw24k = temp.resolve("game24k.smc")
        Files.write(raw24k, headered24k)
        val expected24k = md5Hex(payload24k)
        check(RomHash.compute(Fixtures.SNES, raw24k.toFile()) == expected24k) {
            "24 KiB + 512B SNES ROM must strip copier header"
        }

        // Canonical SNES aliases must also strip the 8 KiB-aligned copier header.
        for (alias in listOf("sfc", "snesna")) {
            val sys = platform(alias, "smc sfc zip")
            check(RomHash.compute(sys, raw24k.toFile()) == expected24k) {
                "Alias $alias must strip SNES copier header"
            }
        }

        // Non-8KiB-aligned payload + 512 bytes must NOT be stripped.
        val unaligned = header + ByteArray(24 * 1024 + 1) { 3 }
        val rawUnaligned = temp.resolve("unaligned.smc")
        Files.write(rawUnaligned, unaligned)
        check(RomHash.compute(Fixtures.SNES, rawUnaligned.toFile()) == md5Hex(unaligned)) {
            "Unaligned SNES ROM must not strip first 512 bytes"
        }
    }

    private fun n64ByteOrderValidation() {
        val z64 = byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40, 1, 2, 3, 4)
        val v64 = byteArrayOf(0x37, 0x80.toByte(), 0x40, 0x12, 2, 1, 4, 3)
        val n64 = byteArrayOf(0x40, 0x12, 0x37, 0x80.toByte(), 4, 3, 2, 1)
        val expected = md5Hex(z64)
        for (bytes in listOf(z64, v64, n64)) {
            val digest = MessageDigest.getInstance("MD5")
            RomHash.read(
                Fixtures.N64,
                java.io.ByteArrayInputStream(bytes),
                bytes.size.toLong(),
                digest,
            )
            check(HexFormat.of().formatHex(digest.digest()) == expected) {
                "Valid N64 byte order ${bytes[0].toInt() and 0xff} failed"
            }
        }
        for (bad in listOf(0x00, 0x12, 0x7f, 0xff)) {
            val invalid = z64.copyOf().also { it[0] = bad.toByte() }
            try {
                RomHash.read(
                    Fixtures.N64,
                    java.io.ByteArrayInputStream(invalid),
                    invalid.size.toLong(),
                    MessageDigest.getInstance("MD5"),
                )
                throw AssertionError("Accepted unsupported N64 first byte 0x${bad.toString(16)}")
            } catch (e: java.io.IOException) {
                check(e.message == "Unsupported N64 byte order") {
                    "Unexpected N64 error message: ${e.message}"
                }
            }
        }
    }

    private fun unknownEntrySizeStreaming() {
        // Choppy stream simulating a ZIP entry whose uncompressed size is unknown (-1L).
        fun choppy(data: ByteArray) =
            object : java.io.ByteArrayInputStream(data) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, minOf(len, 3))
            }

        // Plain flat-MD5 cartridge with unknown size.
        val gba = ByteArray(1000) { (it * 13).toByte() }
        val gbaDigest = MessageDigest.getInstance("MD5")
        RomHash.read(Fixtures.ADVANCE, choppy(gba), -1L, gbaDigest)
        check(HexFormat.of().formatHex(gbaDigest.digest()) == md5Hex(gba)) {
            "Unknown-size GBA stream failed"
        }

        // iNES header stripping with unknown size.
        val nesHeader = ByteArray(16).apply {
            this[0] = 'N'.code.toByte()
            this[1] = 'E'.code.toByte()
            this[2] = 'S'.code.toByte()
            this[3] = 26
        }
        val nesBody = ByteArray(256) { (it + 5).toByte() }
        val nesDigest = MessageDigest.getInstance("MD5")
        RomHash.read(Fixtures.NES, choppy(nesHeader + nesBody), -1L, nesDigest)
        check(HexFormat.of().formatHex(nesDigest.digest()) == md5Hex(nesBody)) {
            "Unknown-size NES stream failed"
        }

        // N64 word-swapped stream with unknown size and 3-byte choppy reads.
        val z64 = byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40, 1, 2, 3, 4, 5, 6, 7, 8)
        val n64 = byteArrayOf(0x40, 0x12, 0x37, 0x80.toByte(), 4, 3, 2, 1, 8, 7, 6, 5)
        val n64Digest = MessageDigest.getInstance("MD5")
        RomHash.read(Fixtures.N64, choppy(n64), -1L, n64Digest)
        check(HexFormat.of().formatHex(n64Digest.digest()) == md5Hex(z64)) {
            "Unknown-size N64 stream failed"
        }

        // SNES 24 KiB + 512B copier header with unknown size.
        val snesBody = ByteArray(24 * 1024) { (it * 3).toByte() }
        val snesDigest = MessageDigest.getInstance("MD5")
        RomHash.read(Fixtures.SNES, choppy(ByteArray(512) + snesBody), -1L, snesDigest)
        check(HexFormat.of().formatHex(snesDigest.digest()) == md5Hex(snesBody)) {
            "Unknown-size SNES stream failed"
        }

        // Empty unknown-size stream must still fail.
        try {
            RomHash.read(
                Fixtures.ADVANCE,
                java.io.ByteArrayInputStream(ByteArray(0)),
                -1L,
                MessageDigest.getInstance("MD5"),
            )
            throw AssertionError("Expected IOException for empty unknown-size stream")
        } catch (_: java.io.IOException) {}
    }

    private fun canonicalSystemsAndCartridgeHashers(temp: Path) {
        val expectedIds =
            mapOf(
                "nds" to 18,
                "gba" to 5,
                "gbc" to 6,
                "gb" to 4,
                "sgb" to 4,
                "n64" to 2,
                "snes" to 3,
                "sfc" to 3,
                "snesna" to 3,
                "nes" to 7,
                "famicom" to 7,
                "genesis" to 1,
                "megadrive" to 1,
                "megadrivejp" to 1,
                "mastersystem" to 11,
                "gamegear" to 15,
                "pcengine" to 8,
                "tg16" to 8,
                "supergrafx" to 8,
                "atari2600" to 25,
                "atarilynx" to 13,
                "lynx" to 13,
                "ngp" to 14,
                "ngpc" to 14,
                "wonderswan" to 53,
                "wonderswancolor" to 53,
                "virtualboy" to 28,
                "sega32x" to 10,
                "sega32xjp" to 10,
                "sega32xna" to 10,
            )
        for ((folder, id) in expectedIds) {
            val sys = platform(folder, "bin rom md sms gg pce a26 lnx ngp ngc ws wsc vb 32x nes")
            check(RomHash.consoleId(sys) == id) {
                "Expected consoleId $id for $folder, got ${RomHash.consoleId(sys)}"
            }
        }

        // Famicom alias must strip iNES header.
        val nesHeader = ByteArray(16).apply {
            this[0] = 'N'.code.toByte()
            this[1] = 'E'.code.toByte()
            this[2] = 'S'.code.toByte()
            this[3] = 26
        }
        val famicomPayload = ByteArray(128) { it.toByte() }
        val famicomFile = temp.resolve("game.nes")
        Files.write(famicomFile, nesHeader + famicomPayload)
        check(
            RomHash.compute(platform("famicom", "nes zip"), famicomFile.toFile()) ==
                md5Hex(famicomPayload)
        ) {
            "Famicom alias must strip iNES header"
        }

        // Flat-MD5 cartridge system (Genesis).
        val genesisPayload = ByteArray(2048) { (it * 5).toByte() }
        val genesisFile = temp.resolve("sonic.md")
        Files.write(genesisFile, genesisPayload)
        check(
            RomHash.compute(platform("genesis", "md bin gen zip"), genesisFile.toFile()) ==
                md5Hex(genesisPayload)
        ) {
            "Genesis flat-MD5 hash mismatch"
        }
    }
}
