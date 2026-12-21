package dev.leita.codec;

import java.nio.charset.StandardCharsets;

/**
 * Sink for the binary formats: big-endian fixed ints, 7-bit variable ints, length-prefixed UTF-8.
 */
public interface DataOutput {

  void writeByte(byte value);

  void writeBytes(byte[] bytes, int offset, int length);

  long getFilePointer();

  default void writeBytes(final byte[] bytes) {
    writeBytes(bytes, 0, bytes.length);
  }

  default void writeInt(final int value) {
    writeByte((byte) (value >>> 24));
    writeByte((byte) (value >>> 16));
    writeByte((byte) (value >>> 8));
    writeByte((byte) value);
  }

  default void writeLong(final long value) {
    writeInt((int) (value >>> 32));
    writeInt((int) value);
  }

  default void writeVInt(final int value) {
    int v = value;
    while ((v & ~0x7F) != 0) {
      writeByte((byte) ((v & 0x7F) | 0x80));
      v >>>= 7;
    }
    writeByte((byte) v);
  }

  default void writeVLong(final long value) {
    long v = value;
    while ((v & ~0x7FL) != 0) {
      writeByte((byte) ((v & 0x7F) | 0x80));
      v >>>= 7;
    }
    writeByte((byte) v);
  }

  default void writeString(final String value) {
    final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    writeVInt(bytes.length);
    writeBytes(bytes, 0, bytes.length);
  }
}
