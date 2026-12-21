package dev.leita.codec;

import java.lang.foreign.MemorySegment;

/**
 * Column storage in compressed-row form: {@code maxDoc + 1} 4-byte offsets, then all values. The
 * values of document d are those at positions [offsets[d], offsets[d+1]). Numeric values are 8
 * bytes each, ordinals 4 bytes each.
 */
public final class DocValuesFormat {

  private DocValuesFormat() {}

  /** Collects the values document by document, then writes them in one pass. */
  public static final class NumericWriter {
    private final IntArrayList offsets = new IntArrayList();
    private final LongArrayList values = new LongArrayList();

    public NumericWriter() {
      offsets.add(0);
    }

    /** Adds the next document; null or empty means it has no value. */
    public void addDoc(final long[] docValues) {
      if (docValues != null) {
        for (final long value : docValues) {
          values.add(value);
        }
      }
      offsets.add(values.size());
    }

    public long write(final IndexOutput out) {
      final long start = out.getFilePointer();
      for (int i = 0; i < offsets.size(); i++) {
        out.writeInt(offsets.get(i));
      }
      for (int i = 0; i < values.size(); i++) {
        out.writeLong(values.get(i));
      }
      return start;
    }
  }

  public static final class OrdinalWriter {
    private final IntArrayList offsets = new IntArrayList();
    private final IntArrayList ordinals = new IntArrayList();

    public OrdinalWriter() {
      offsets.add(0);
    }

    /** The ordinals of a document must be sorted and distinct. */
    public void addDoc(final int[] docOrdinals) {
      if (docOrdinals != null) {
        for (final int ordinal : docOrdinals) {
          ordinals.add(ordinal);
        }
      }
      offsets.add(ordinals.size());
    }

    public long write(final IndexOutput out) {
      final long start = out.getFilePointer();
      for (int i = 0; i < offsets.size(); i++) {
        out.writeInt(offsets.get(i));
      }
      for (int i = 0; i < ordinals.size(); i++) {
        out.writeInt(ordinals.get(i));
      }
      return start;
    }
  }

  public static NumericDocValues numericReader(
      final MemorySegment file, final long start, final int maxDoc) {
    final long valuesStart = start + 4L * (maxDoc + 1);
    return new NumericDocValues() {
      @Override
      public int count(final int doc) {
        return ByteReader.intAt(file, start + 4L * (doc + 1))
            - ByteReader.intAt(file, start + 4L * doc);
      }

      @Override
      public long value(final int doc, final int index) {
        return ByteReader.longAt(
            file, valuesStart + 8L * (ByteReader.intAt(file, start + 4L * doc) + index));
      }
    };
  }

  public static SortedSetDocValues ordinalReader(
      final MemorySegment file, final long start, final int maxDoc, final Terms terms) {
    final long ordinalsStart = start + 4L * (maxDoc + 1);
    return new SortedSetDocValues() {
      @Override
      public int count(final int doc) {
        return ByteReader.intAt(file, start + 4L * (doc + 1))
            - ByteReader.intAt(file, start + 4L * doc);
      }

      @Override
      public long ord(final int doc, final int index) {
        return ByteReader.intAt(
            file, ordinalsStart + 4L * (ByteReader.intAt(file, start + 4L * doc) + index));
      }

      @Override
      public String lookupOrd(final long ord) {
        return terms.termAt(ord);
      }

      @Override
      public long valueCount() {
        return terms.size();
      }
    };
  }
}
