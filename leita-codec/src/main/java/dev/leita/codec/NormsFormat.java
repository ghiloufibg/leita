package dev.leita.codec;

import java.lang.foreign.MemorySegment;

/** One 4-byte big-endian token count per document, so a reader seeks to {@code start + 4 * doc}. */
public final class NormsFormat {

  private NormsFormat() {}

  /** Writes the lengths of all documents and returns the offset where they start. */
  public static long write(final IndexOutput out, final int[] lengths) {
    final long start = out.getFilePointer();
    for (final int length : lengths) {
      out.writeInt(length);
    }
    return start;
  }

  public static Norms reader(final MemorySegment file, final long start) {
    return doc -> ByteReader.intAt(file, start + 4L * doc);
  }
}
