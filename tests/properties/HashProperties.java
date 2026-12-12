package town.aly.luma;

import static org.quicktheories.QuickTheory.qt;
import static org.quicktheories.generators.SourceDSL.*;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

final class HashProperties {
    private final Path dir;

    private HashProperties(Path dir) {
        this.dir = dir;
    }

    static void run(long seed, int cases) throws Exception {
        Path dir = Files.createTempDirectory("rom-hash");
        try {
            HashProperties hashes = new HashProperties(dir);
            // Each example writes several files. Shrink sizes and seeds instead of byte arrays.
            var theory =
                    qt().withFixedSeed(seed).withExamples(Math.max(1, Math.min(200, cases / 10)));
            var data = integers().all();
            var size =
                    arbitrary()
                            .pick(
                                    1, 15, 16, 17, 511, 512, 513, 32767, 32768, 32769, 65519, 65520,
                                    65521, 65535, 65536, 65537);
            theory.forAll(
                            size,
                            data,
                            arbitrary().pick(Platform.ADVANCE, Platform.GAME_BOY, Platform.COLOR))
                    .checkAssert(hashes::cartridges);
            theory.forAll(arbitrary().pick(1, 2, 16383, 16384, 16385, 32769), data)
                    .checkAssert(hashes::n64);
            theory.forAll(
                            arbitrary().pick("97", "79", "97I", "79I", "9I7", "7I9", "I97", "I79"),
                            arbitrary().pick(-1, 0, 1, 2559, 2560, 2561),
                            booleans().all(),
                            data)
                    .checkAssert(hashes::ds);
            hashes.both(Platform.ADVANCE, "gba", new byte[0], null);
            for (int games : List.of(0, 2, 3))
                check(Platform.ADVANCE, hashes.archive("gba", new byte[] {1}, games), null);
        } finally {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                for (Path file : files) Files.delete(file);
            }
            Files.delete(dir);
        }
    }

    private void cartridges(int size, int seed, Platform plain) {
        Random random = new Random(seed);
        byte[] payload = bytes(random, size);
        both(plain, plain.folder, payload, md5(payload));

        byte[] header = bytes(random, 16);
        header[0] = 'N';
        header[1] = 'E';
        header[2] = 'S';
        header[3] = 26;
        both(Platform.NES, "nes", join(header, payload), md5(payload));
        if (size <= 16) {
            byte[] shortImage = Arrays.copyOf(header, size);
            both(Platform.NES, "nes", shortImage, size < 16 ? md5(shortImage) : md5());
        }
        header[3] = 25;
        byte[] nearMiss = join(header, payload);
        both(Platform.NES, "nes", nearMiss, md5(nearMiss));

        // A copier prefix is meaningful only in front of whole 32 KiB banks.
        byte[] prefixed = join(bytes(random, 512), payload);
        both(Platform.SNES, "smc", prefixed, md5(size % 32768 == 0 ? payload : prefixed));
    }

    private void n64(int words, int seed) {
        byte[] big = bytes(new Random(seed), words * 4);
        ByteBuffer.wrap(big).putInt(0x80371240);
        String expected = md5(big);
        both(Platform.N64, "z64", big, expected);
        // Encode the same numeric values in little endian units of two different widths.
        ByteBuffer little = ByteBuffer.allocate(big.length).order(ByteOrder.LITTLE_ENDIAN);
        little.asShortBuffer().put(ByteBuffer.wrap(big).asShortBuffer());
        both(Platform.N64, "v64", little.array(), expected);
        little.asIntBuffer().put(ByteBuffer.wrap(big).asIntBuffer());
        both(Platform.N64, "n64", little.array(), expected);
        both(Platform.N64, "n64", Arrays.copyOf(little.array(), big.length - 1), null);
    }

    // Build the image in physical order. Assemble the oracle from the original logical parts.
    private void ds(String order, int iconBytes, boolean wrapped, int seed) {
        Random random = new Random(seed);
        byte[] arm9 = bytes(random, 1 + random.nextInt(1024));
        byte[] arm7 = bytes(random, 1 + random.nextInt(512));
        byte[] icon = bytes(random, 2561);
        ByteBuffer header = ByteBuffer.wrap(bytes(random, 512)).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x2c, arm9.length).putInt(0x3c, arm7.length).putInt(0x68, 0);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (char part : order.toCharArray()) {
            body.writeBytes(bytes(random, random.nextInt(32)));
            int offset = 512 + body.size();
            switch (part) {
                case '9' -> {
                    header.putInt(0x20, offset);
                    body.writeBytes(arm9);
                }
                case '7' -> {
                    header.putInt(0x30, offset);
                    body.writeBytes(arm7);
                }
                case 'I' -> {
                    // Only a trailing icon can be truncated. -1 places it one byte past EOF.
                    if (!order.endsWith("I")) iconBytes = 2560;
                    header.putInt(0x68, offset + (iconBytes < 0 ? 1 : 0));
                    body.write(icon, 0, Math.max(0, iconBytes));
                }
            }
        }
        if (!order.contains("I")) iconBytes = 0;
        byte[] padded = new byte[2560];
        System.arraycopy(icon, 0, padded, 0, Math.min(padded.length, Math.max(0, iconBytes)));
        String expected = md5(Arrays.copyOf(header.array(), 352), arm9, arm7, padded);
        byte[] prefix = new byte[0];
        if (wrapped) {
            prefix = bytes(random, 512);
            ByteBuffer.wrap(prefix)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(0, 0xea00002e)
                    .putInt(0xb0, 0x00964644);
        }
        byte[] image = join(prefix, header.array(), body.toByteArray());
        both(Platform.DS, "nds", image, expected);
        if (!order.endsWith("I")) {
            both(Platform.DS, "nds", Arrays.copyOf(image, image.length - 1), null);
        } else {
            // Move ARM7 onto ARM9 while retaining the original file length and program sizes.
            header.putInt(0x30, header.getInt(0x20));
            both(Platform.DS, "nds", join(prefix, header.array(), body.toByteArray()), null);
        }
    }

    private static byte[] bytes(Random random, int size) {
        byte[] bytes = new byte[size];
        random.nextBytes(bytes);
        return bytes;
    }

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    private static String md5(byte[]... parts) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(join(parts)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private Path archive(String extension, byte[] image, int games) throws IOException {
        Path zip = dir.resolve("game.ZiP");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.setLevel(Deflater.BEST_SPEED);
            for (String name :
                    List.of(
                            "readme.txt",
                            extension.equals("nds") ? "ignored.gba" : "ignored.nds",
                            "other.zip",
                            "dir/.hidden." + extension,
                            "folder." + extension + "/")) out.putNextEntry(new ZipEntry(name));
            for (int i = 0; i < games; i++) {
                out.putNextEntry(
                        new ZipEntry("folder/Game" + i + "." + extension.toUpperCase(Locale.ROOT)));
                out.write(image);
            }
        }
        return zip;
    }

    private void both(Platform system, String extension, byte[] image, String expected) {
        try {
            check(system, Files.write(dir.resolve("game." + extension), image), expected);
            check(system, archive(extension, image, 1), expected);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // A null expectation requires IOException, the signal Achievements.match uses to skip a game.
    private static void check(Platform system, Path file, String expected) {
        String label = system + " " + file.getFileName();
        try {
            String actual = RomHash.compute(system, file.toFile());
            if (!actual.equals(expected))
                throw new AssertionError(label + " expected " + expected + ", got " + actual);
        } catch (IOException e) {
            if (expected != null) throw new AssertionError(label, e);
        }
    }
}
