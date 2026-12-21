package dev.leita.codec;

import java.util.Arrays;

/** Growable primitive int array. */
public final class IntArrayList {

  private int[] values = new int[16];
  private int size;

  public void add(final int value) {
    if (size == values.length) {
      values = Arrays.copyOf(values, size * 2);
    }
    values[size++] = value;
  }

  public int get(final int index) {
    return values[index];
  }

  public int size() {
    return size;
  }

  public void clear() {
    size = 0;
  }
}
