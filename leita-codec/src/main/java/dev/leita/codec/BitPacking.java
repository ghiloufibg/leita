package dev.leita.codec;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Frame-of-reference bit packing of blocks of {@value #BLOCK_SIZE} non-negative ints.
 *
 * <p>Layout: every value takes the same number of bits b, the smallest that fits the largest value
 * of the block. The values form a bit stream, value i at bits [i*b, (i+1)*b), least significant bit
 * first, and bit k of the stream is bit (k mod 8) of byte (k div 8). The stream is exactly 16*b
 * bytes long because 128*b is a multiple of 8. A block of zeros takes no bytes (b = 0).
 */
public final class BitPacking {

  public static final int BLOCK_SIZE = 128;

  private BitPacking() {}

  public static int bitsRequired(final int[] values, final int count) {
    int max = 0;
    for (int i = 0; i < count; i++) {
      max |= values[i];
    }
    return 32 - Integer.numberOfLeadingZeros(max);
  }

  /** Writes the bit width byte then the packed values; the array must hold a full block. */
  public static void pack(final int[] values, final DataOutput out) {
    final int bits = bitsRequired(values, BLOCK_SIZE);
    out.writeByte((byte) bits);
    if (bits == 0) {
      return;
    }
    final long mask = (1L << bits) - 1;
    long accumulator = 0;
    int accumulated = 0;
    for (int i = 0; i < BLOCK_SIZE; i++) {
      accumulator |= (values[i] & mask) << accumulated;
      accumulated += bits;
      while (accumulated >= 8) {
        out.writeByte((byte) accumulator);
        accumulator >>>= 8;
        accumulated -= 8;
      }
    }
  }

  /** Reads one packed block starting at the position and returns the position after it. */
  public static long unpack(final MemorySegment file, final long position, final int[] target) {
    long pos = position;
    final int bits = file.get(ValueLayout.JAVA_BYTE, pos++);
    if (bits == 0) {
      java.util.Arrays.fill(target, 0, BLOCK_SIZE, 0);
      return pos;
    }
    final long mask = (1L << bits) - 1;
    long accumulator = 0;
    int accumulated = 0;
    for (int i = 0; i < BLOCK_SIZE; i++) {
      while (accumulated < bits) {
        accumulator |= (file.get(ValueLayout.JAVA_BYTE, pos++) & 0xFFL) << accumulated;
        accumulated += 8;
      }
      target[i] = (int) (accumulator & mask);
      accumulator >>>= bits;
      accumulated -= bits;
    }
    return pos;
  }

  /**
   * Number of bytes {@link #pack} writes for a block of the given width, including the width byte.
   */
  public static int packedSize(final int bits) {
    return 1 + 16 * bits;
  }
}
