package town.aly.luma;

import java.io.*;
import java.nio.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** RetroAchievements content IDs. Decompress in memory without extracting any files. */
final class RomHash {
    private static final int LIMIT = 64 * 1024 * 1024;

    static String compute(Platform system, File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            if (file.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) {
                try (ZipFile zip = new ZipFile(file)) {
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    ZipEntry rom = null;
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        String name = new File(entry.getName()).getName();
                        if (entry.isDirectory()
                                || !system.playable(name)
                                || name.toLowerCase(Locale.ROOT).endsWith(".zip")) continue;
                        if (rom != null) throw new IOException("Multiple games in archive");
                        rom = entry;
                    }
                    if (rom == null) throw new IOException("No game in archive");
                    try (InputStream stream = zip.getInputStream(rom)) {
                        read(system, stream, rom.getSize(), digest);
                    }
                }
            } else
                try (InputStream stream = new FileInputStream(file)) {
                    read(system, stream, file.length(), digest);
                }
            StringBuilder key = new StringBuilder(32);
            for (byte b : digest.digest())
                key.append(Integer.toHexString((b & 255) + 256).substring(1));
            return key.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void read(Platform system, InputStream input, long size, MessageDigest digest)
            throws IOException {
        if (system == Platform.DS) {
            readDs(input, digest);
            return;
        }
        if (size <= 0 || size > LIMIT) throw new IOException("Invalid cartridge length");
        byte[] block = new byte[65536];
        int remaining = (int) size, swap = 1;
        while (remaining > 0) {
            int count = Math.min(remaining, block.length);
            new DataInputStream(input).readFully(block, 0, count);
            int start = 0;
            if (remaining == size) {
                if (system == Platform.SNES && size % 32768 == 512) start = 512;
                if (system == Platform.NES
                        && count >= 16
                        && block[0] == 'N'
                        && block[1] == 'E'
                        && block[2] == 'S'
                        && block[3] == 26) start = 16;
                if (system == Platform.N64) swap = block[0] == 0x37 ? 2 : block[0] == 0x40 ? 4 : 1;
            }
            if (count % swap != 0) throw new IOException("Partial N64 word");
            if (swap > 1)
                for (int i = 0; i < count; i += swap)
                    for (int j = 0; j < swap / 2; j++) {
                        byte tmp = block[i + j];
                        block[i + j] = block[i + swap - 1 - j];
                        block[i + swap - 1 - j] = tmp;
                    }
            digest.update(block, start, count - start);
            remaining -= count;
        }
    }

    // Hash the header, both CPU programs, and icon block in that order, regardless of file order.
    private static void readDs(InputStream input, MessageDigest digest) throws IOException {
        DataInputStream stream = new DataInputStream(input);
        byte[] raw = new byte[512];
        stream.readFully(raw);
        ByteBuffer header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (header.getInt(0) == 0xea00002e && header.getInt(0xb0) == 0x00964644)
            stream.readFully(raw);
        digest.update(raw, 0, 0x160);
        int[] offsets = {header.getInt(0x20), header.getInt(0x30), header.getInt(0x68)};
        int a = header.getInt(0x2c), b = header.getInt(0x3c);
        if (a < 0 || b < 0 || a + (long) b > 16 * 1024 * 1024)
            throw new IOException("Invalid DS header");
        byte[][] parts = {new byte[a], new byte[b], new byte[0xa00]};
        int at = 512;
        for (int index : sorted(offsets)) {
            int offset = offsets[index];
            if (index == 2 && offset == 0) continue;
            if (offset < at || offset > 512 * 1024 * 1024)
                throw new IOException("Invalid DS layout");
            try {
                while (at < offset) {
                    int skipped = stream.skipBytes(offset - at);
                    if (skipped <= 0) throw new EOFException();
                    at += skipped;
                }
                stream.readFully(parts[index]);
            } catch (EOFException e) {
                // A trimmed image may omit some or all of the optional icon. Zero-fill the rest.
                if (index != 2) throw e;
            }
            at = offset + parts[index].length;
        }
        for (byte[] part : parts) digest.update(part);
    }

    private static Integer[] sorted(int[] offsets) {
        Integer[] order = {0, 1, 2};
        Arrays.sort(order, Comparator.comparingInt(i -> offsets[i]));
        return order;
    }
}
