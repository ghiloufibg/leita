package dev.leita.codec;

import java.util.Arrays;

/** Growable primitive long array. */
public final class LongArrayList {

  private long[] values = new long[16];
  private int size;

  public void add(final long value) {
    if (size == values.length) {
      values = Arrays.copyOf(values, size * 2);
    }
    values[size++] = value;
  }

  public long get(final int index) {
    return values[index];
  }

  public int size() {
    return size;
  }

  public void clear() {
    size = 0;
  }
}
