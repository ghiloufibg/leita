package dev.leita.index;

import dev.leita.codec.CodecUtil;
import dev.leita.codec.DocValuesFormat;
import dev.leita.codec.MappedFile;
import dev.leita.codec.Norms;
import dev.leita.codec.NormsFormat;
import dev.leita.codec.NumericDocValues;
import dev.leita.codec.SortedSetDocValues;
import dev.leita.codec.StoredFieldsFormat;
import dev.leita.codec.TermDictionaryReader;
import dev.leita.codec.Terms;
import dev.leita.core.FieldMapping;
import dev.leita.core.LeitaIndexException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An immutable, memory-mapped segment. The mappings live in a shared arena that is closed when the
 * last reference is released, so a searcher can keep reading while a merge retires the segment.
 */
public final class DiskSegment {

  private final SegmentInfo info;
  private final Arena arena;
  private final Map<String, FieldReader> fields = new LinkedHashMap<>();
  private final StoredFieldsFormat.Reader storedFields;
  private final AtomicInteger references = new AtomicInteger(1);
  private volatile Runnable onClose = () -> {};

  private DiskSegment(final SegmentInfo info, final Arena arena, final MemorySegment[] files) {
    this.info = info;
    this.arena = arena;
    final MemorySegment terms = files[0];
    final MemorySegment docs = files[1];
    final MemorySegment positions = files[2];
    final MemorySegment norms = files[3];
    final MemorySegment docValues = files[4];
    this.storedFields = StoredFieldsFormat.reader(files[5]);
    for (final SegmentInfo.FieldInfo field : info.fields()) {
      fields.put(
          field.mapping().name(),
          new DiskFieldReader(field, info.maxDoc(), terms, docs, positions, norms, docValues));
    }
  }

  /** Maps the segment files; the checksums are verified unless the files were just written. */
  public static DiskSegment open(final Path dir, final String name, final boolean verify) {
    final SegmentInfo info = SegmentInfoFormat.read(dir, name, verify);
    final String[] codecs = {
      "LeitaTerms",
      "LeitaDocs",
      "LeitaPositions",
      "LeitaNorms",
      "LeitaDocValues",
      "LeitaStoredFields"
    };
    final String[] extensions = {"tim", "doc", "pos", "nrm", "dvd", "fdt"};
    final Arena arena = Arena.ofShared();
    try {
      final MemorySegment[] files = new MemorySegment[extensions.length];
      for (int i = 0; i < files.length; i++) {
        final String fileName = SegmentInfo.fileName(name, extensions[i]);
        files[i] = MappedFile.map(dir.resolve(fileName), arena);
        if (verify) {
          CodecUtil.verifyChecksum(files[i], fileName);
        }
        CodecUtil.checkHeader(files[i], fileName, codecs[i], 1);
      }
      return new DiskSegment(info, arena, files);
    } catch (final RuntimeException e) {
      arena.close();
      throw e;
    }
  }

  public SegmentInfo info() {
    return info;
  }

  public String name() {
    return info.name();
  }

  public int maxDoc() {
    return info.maxDoc();
  }

  /** The segment as seen with the given deletions. */
  public SegmentReader reader(final LiveDocs liveDocs) {
    return new View(liveDocs);
  }

  public void setOnClose(final Runnable callback) {
    this.onClose = callback;
  }

  /** Takes a reference; returns false when the segment was already closed. */
  public boolean tryIncRef() {
    while (true) {
      final int current = references.get();
      if (current <= 0) {
        return false;
      }
      if (references.compareAndSet(current, current + 1)) {
        return true;
      }
    }
  }

  public void incRef() {
    if (!tryIncRef()) {
      throw new LeitaIndexException("segment [" + name() + "] is already closed");
    }
  }

  public void decRef() {
    final int remaining = references.decrementAndGet();
    if (remaining == 0) {
      arena.close();
      onClose.run();
    } else if (remaining < 0) {
      throw new IllegalStateException("segment [" + name() + "] released too many times");
    }
  }

  private final class View implements SegmentReader {

    private final LiveDocs liveDocs;

    View(final LiveDocs liveDocs) {
      this.liveDocs = liveDocs;
    }

    @Override
    public String name() {
      return info.name();
    }

    @Override
    public int maxDoc() {
      return info.maxDoc();
    }

    @Override
    public LiveDocs liveDocs() {
      return liveDocs;
    }

    @Override
    public FieldReader field(final String name) {
      return fields.get(name);
    }

    @Override
    public Set<String> fieldNames() {
      return Collections.unmodifiableSet(fields.keySet());
    }

    @Override
    public Map<String, Object> source(final int doc) {
      return storedFields.source(doc);
    }
  }

  private static final class DiskFieldReader implements FieldReader {

    private final FieldMapping mapping;
    private final int docCount;
    private final long sumLength;
    private final Terms terms;
    private final Norms norms;
    private final NumericDocValues numeric;
    private final SortedSetDocValues sorted;

    DiskFieldReader(
        final SegmentInfo.FieldInfo field,
        final int maxDoc,
        final MemorySegment termsFile,
        final MemorySegment docs,
        final MemorySegment positions,
        final MemorySegment normsFile,
        final MemorySegment docValues) {
      this.mapping = field.mapping();
      this.docCount = field.docCount();
      this.sumLength = field.sumLength();
      if (mapping.type().hasPostings()) {
        this.terms =
            new TermDictionaryReader(
                termsFile,
                field.dictionary(),
                docs,
                mapping.type().hasPositions() ? positions : null);
        this.norms =
            mapping.type().hasNorms() ? NormsFormat.reader(normsFile, field.normsStart()) : null;
        this.sorted =
            mapping.type().hasNorms()
                ? null
                : DocValuesFormat.ordinalReader(docValues, field.docValuesStart(), maxDoc, terms);
        this.numeric = null;
      } else {
        this.terms = null;
        this.norms = null;
        this.sorted = null;
        this.numeric = DocValuesFormat.numericReader(docValues, field.docValuesStart(), maxDoc);
      }
    }

    @Override
    public FieldMapping mapping() {
      return mapping;
    }

    @Override
    public Terms terms() {
      return terms;
    }

    @Override
    public Norms norms() {
      return norms;
    }

    @Override
    public NumericDocValues numericValues() {
      return numeric;
    }

    @Override
    public SortedSetDocValues sortedValues() {
      return sorted;
    }

    @Override
    public int docCount() {
      return docCount;
    }

    @Override
    public long sumLength() {
      return sumLength;
    }
  }
}
