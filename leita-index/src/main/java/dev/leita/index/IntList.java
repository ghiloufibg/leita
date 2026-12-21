package dev.leita.index;

import java.util.Arrays;

/** Growable primitive int array. */
final class IntList {

  private int[] values = new int[4];
  private int size;

  void add(final int value) {
    if (size == values.length) {
      values = Arrays.copyOf(values, size + (size >> 1) + 4);
    }
    values[size++] = value;
  }

  int get(final int index) {
    return values[index];
  }

  void set(final int index, final int value) {
    values[index] = value;
  }

  int size() {
    return size;
  }

  int[] toArray() {
    return Arrays.copyOf(values, size);
  }
}
