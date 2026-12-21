package dev.leita.codec;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Cursor over a memory-mapped file, the read-side counterpart of {@link DataOutput}. */
public final class ByteReader {

  static final ValueLayout.OfInt INT_BE =
      ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
  static final ValueLayout.OfLong LONG_BE =
      ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);

  private final MemorySegment segment;
  private long position;

  public ByteReader(final MemorySegment segment, final long position) {
    this.segment = segment;
    this.position = position;
  }

  public static int intAt(final MemorySegment segment, final long position) {
    return segment.get(INT_BE, position);
  }

  public static long longAt(final MemorySegment segment, final long position) {
    return segment.get(LONG_BE, position);
  }

  public long position() {
    return position;
  }

  public void seek(final long newPosition) {
    position = newPosition;
  }

  public byte readByte() {
    return segment.get(ValueLayout.JAVA_BYTE, position++);
  }

  public int readInt() {
    final int value = segment.get(INT_BE, position);
    position += 4;
    return value;
  }

  public long readLong() {
    final long value = segment.get(LONG_BE, position);
    position += 8;
    return value;
  }

  public int readVInt() {
    byte b = readByte();
    int value = b & 0x7F;
    for (int shift = 7; (b & 0x80) != 0; shift += 7) {
      b = readByte();
      value |= (b & 0x7F) << shift;
    }
    return value;
  }

  public long readVLong() {
    byte b = readByte();
    long value = b & 0x7FL;
    for (int shift = 7; (b & 0x80) != 0; shift += 7) {
      b = readByte();
      value |= (b & 0x7FL) << shift;
    }
    return value;
  }

  public void readBytes(final byte[] target, final int offset, final int length) {
    MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, position, target, offset, length);
    position += length;
  }

  public String readString() {
    final byte[] bytes = new byte[readVInt()];
    readBytes(bytes, 0, bytes.length);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  /** Moves past a variable-length integer without decoding it. */
  public void skipVInt() {
    while ((segment.get(ValueLayout.JAVA_BYTE, position++) & 0x80) != 0) {
      // continuation bytes
    }
  }
}
