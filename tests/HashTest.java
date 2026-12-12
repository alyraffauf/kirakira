package town.aly.luma;

import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.*;

public final class HashTest {
    public static void main(String[] args) throws Exception {
        // Both programs are present, but the file ends before the optional icon.
        byte[] image = new byte[520];
        ByteBuffer.wrap(image)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x20, 512)
                .putInt(0x2c, 4)
                .putInt(0x30, 516)
                .putInt(0x3c, 4)
                .putInt(0x68, 1024)
                .putInt(512, 9)
                .putInt(516, 7);
        MessageDigest digest = MessageDigest.getInstance("MD5");
        digest.update(image, 0, 352);
        digest.update(image, 512, 8);
        String expected = HexFormat.of().formatHex(digest.digest(new byte[2560]));

        Path temp = Files.createTempDirectory("ds-hash");
        Path raw = temp.resolve("game.nds"), zip = temp.resolve("game.zip");
        try {
            Files.write(raw, image);
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
                out.putNextEntry(new ZipEntry("game.nds"));
                out.write(image);
            }
            for (Path file : new Path[] {raw, zip}) {
                if (!expected.equals(RomHash.compute(Fixtures.DS, file.toFile())))
                    throw new AssertionError("Expected zero-filled missing icon for " + file);
            }
        } finally {
            Files.deleteIfExists(zip);
            Files.deleteIfExists(raw);
            Files.delete(temp);
        }
    }
}
