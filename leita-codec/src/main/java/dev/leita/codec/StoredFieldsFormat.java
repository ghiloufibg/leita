package dev.leita.codec;

import java.lang.foreign.MemorySegment;
import java.util.Map;

/** Stored documents: the encoded bodies back to back, then {@code maxDoc + 1} 8-byte offsets. */
public final class StoredFieldsFormat {

  private StoredFieldsFormat() {}

  public static final class Writer {
    private final IndexOutput out;
    private final LongArrayList offsets = new LongArrayList();
    private final long start;

    public Writer(final IndexOutput out) {
      this.out = out;
      this.start = out.getFilePointer();
      offsets.add(0);
    }

    public void addDoc(final Map<String, Object> source) {
      out.writeBytes(ValueCodec.encode(source));
      offsets.add(out.getFilePointer() - start);
    }

    /** Writes the offset table and returns where the stored fields start. */
    public long finish() {
      final long tableStart = out.getFilePointer();
      for (int i = 0; i < offsets.size(); i++) {
        out.writeLong(offsets.get(i));
      }
      out.writeLong(start);
      out.writeLong(tableStart);
      return start;
    }
  }

  /** Reads the trailer that {@link Writer#finish()} leaves just before the footer. */
  public static Reader reader(final MemorySegment file) {
    final long trailer = CodecUtil.footerStart(file) - 16;
    return new Reader(file, ByteReader.longAt(file, trailer), ByteReader.longAt(file, trailer + 8));
  }

  public static final class Reader {
    private final MemorySegment file;
    private final long start;
    private final long tableStart;

    Reader(final MemorySegment file, final long start, final long tableStart) {
      this.file = file;
      this.start = start;
      this.tableStart = tableStart;
    }

    public Map<String, Object> source(final int doc) {
      final long from = start + ByteReader.longAt(file, tableStart + 8L * doc);
      return ValueCodec.decodeDocument(new ByteReader(file, from));
    }
  }
}
