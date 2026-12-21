package dev.leita.codec;

import dev.leita.core.LeitaCorruptionException;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;

/**
 * Every file starts with a header (magic, codec name, version) and ends with a footer (magic,
 * CRC-32 of all preceding bytes), so truncation and bit flips are detected when a file is opened.
 */
public final class CodecUtil {

  public static final int MAGIC = 0x4C454954;
  private static final int FOOTER_MAGIC = ~MAGIC;
  public static final int FOOTER_LENGTH = 12;

  private CodecUtil() {}

  public static void writeHeader(final DataOutput out, final String codec, final int version) {
    out.writeInt(MAGIC);
    out.writeString(codec);
    out.writeInt(version);
  }

  public static void writeFooter(final IndexOutput out) {
    out.writeInt(FOOTER_MAGIC);
    out.writeLong(out.checksum());
  }

  /** Validates the header and returns the position right after it. */
  public static long checkHeader(
      final MemorySegment file, final String fileName, final String codec, final int version) {
    try {
      final ByteReader in = new ByteReader(file, 0);
      if (in.readInt() != MAGIC) {
        throw new LeitaCorruptionException(fileName + " is not a Leita file (bad magic)");
      }
      final String foundCodec = in.readString();
      if (!foundCodec.equals(codec)) {
        throw new LeitaCorruptionException(
            fileName + " has codec [" + foundCodec + "], expected [" + codec + "]");
      }
      final int foundVersion = in.readInt();
      if (foundVersion != version) {
        throw new LeitaCorruptionException(
            fileName + " has version " + foundVersion + ", expected " + version);
      }
      return in.position();
    } catch (final IndexOutOfBoundsException e) {
      throw new LeitaCorruptionException(fileName + " is truncated (header)", e);
    }
  }

  /** Recomputes the CRC-32 of the whole file and compares it with the footer. */
  public static void verifyChecksum(final MemorySegment file, final String fileName) {
    final long size = file.byteSize();
    if (size < FOOTER_LENGTH) {
      throw new LeitaCorruptionException(fileName + " is truncated (no footer)");
    }
    if (ByteReader.intAt(file, size - FOOTER_LENGTH) != FOOTER_MAGIC) {
      throw new LeitaCorruptionException(fileName + " is truncated or corrupted (bad footer)");
    }
    final long expected = ByteReader.longAt(file, size - 8);
    final CRC32 crc = new CRC32();
    final long end = size - 8;
    final long chunk = 1L << 20;
    for (long offset = 0; offset < end; offset += chunk) {
      final ByteBuffer slice = file.asSlice(offset, Math.min(chunk, end - offset)).asByteBuffer();
      crc.update(slice);
    }
    if (crc.getValue() != expected) {
      throw new LeitaCorruptionException(fileName + " failed its checksum, the file is corrupted");
    }
  }

  /** Position of the first byte of the footer. */
  public static long footerStart(final MemorySegment file) {
    return file.byteSize() - FOOTER_LENGTH;
  }
}
