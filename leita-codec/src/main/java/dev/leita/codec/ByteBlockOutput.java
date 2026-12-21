package dev.leita.codec;

import java.util.Arrays;

/**
 * In-memory {@link DataOutput}, used to assemble a block whose size must be known before writing.
 */
public final class ByteBlockOutput implements DataOutput {

  private byte[] buffer = new byte[256];
  private int size;

  @Override
  public void writeByte(final byte value) {
    if (size == buffer.length) {
      buffer = Arrays.copyOf(buffer, buffer.length * 2);
    }
    buffer[size++] = value;
  }

  @Override
  public void writeBytes(final byte[] bytes, final int offset, final int length) {
    if (size + length > buffer.length) {
      buffer = Arrays.copyOf(buffer, Math.max(buffer.length * 2, size + length));
    }
    System.arraycopy(bytes, offset, buffer, size, length);
    size += length;
  }

  @Override
  public long getFilePointer() {
    return size;
  }

  public void reset() {
    size = 0;
  }

  public void writeTo(final DataOutput target) {
    target.writeBytes(buffer, 0, size);
  }

  public byte[] toByteArray() {
    return Arrays.copyOf(buffer, size);
  }
}
