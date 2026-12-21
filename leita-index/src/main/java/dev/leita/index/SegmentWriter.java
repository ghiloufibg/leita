package dev.leita.index;

import dev.leita.codec.CodecUtil;
import dev.leita.codec.DocValuesFormat;
import dev.leita.codec.IndexOutput;
import dev.leita.codec.Norms;
import dev.leita.codec.NormsFormat;
import dev.leita.codec.NumericDocValues;
import dev.leita.codec.PostingsEnum;
import dev.leita.codec.PostingsWriter;
import dev.leita.codec.SortedSetDocValues;
import dev.leita.codec.StoredFieldsFormat;
import dev.leita.codec.TermDictionaryWriter;
import dev.leita.codec.TermMeta;
import dev.leita.codec.TermsEnum;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.TermOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * Writes a segment from one or more readers. Flushing the indexing buffer is a merge of one reader;
 * a real merge combines several. Deleted documents are dropped and doc ids are compacted, terms are
 * merged with a k-way merge and postings are copied block by block through the codec.
 */
public final class SegmentWriter {

  private SegmentWriter() {}

  /** Returns null when the sources hold no live document. */
  public static SegmentInfo write(
      final Path dir, final String name, final List<SegmentReader> sources, final boolean sync) {
    final int[][] remap = new int[sources.size()][];
    int maxDoc = 0;
    for (int i = 0; i < sources.size(); i++) {
      final SegmentReader source = sources.get(i);
      remap[i] = new int[source.maxDoc()];
      for (int doc = 0; doc < source.maxDoc(); doc++) {
        remap[i][doc] = source.liveDocs().isLive(doc) ? maxDoc++ : -1;
      }
    }
    if (maxDoc == 0) {
      return null;
    }
    final TreeMap<String, FieldMapping> fields = new TreeMap<>();
    for (final SegmentReader source : sources) {
      for (final String field : source.fieldNames()) {
        fields.putIfAbsent(field, source.field(field).mapping());
      }
    }

    try (Files files = new Files(dir, name)) {
      final List<SegmentInfo.FieldInfo> infos = new ArrayList<>();
      for (final FieldMapping mapping : fields.values()) {
        infos.add(new FieldWriter(files, mapping, sources, remap, maxDoc).write());
      }
      writeStoredFields(files, sources, remap);
      files.finish(sync);
      final SegmentInfo info = new SegmentInfo(name, maxDoc, infos);
      SegmentInfoFormat.write(dir, info, sync);
      return info;
    }
  }

  private static void writeStoredFields(
      final Files files, final List<SegmentReader> sources, final int[][] remap) {
    final StoredFieldsFormat.Writer writer = new StoredFieldsFormat.Writer(files.stored);
    for (int i = 0; i < sources.size(); i++) {
      for (int doc = 0; doc < remap[i].length; doc++) {
        if (remap[i][doc] >= 0) {
          writer.addDoc(sources.get(i).source(doc));
        }
      }
    }
    writer.finish();
  }

  private static final class Files implements AutoCloseable {
    final IndexOutput terms;
    final IndexOutput docs;
    final IndexOutput positions;
    final IndexOutput norms;
    final IndexOutput docValues;
    final IndexOutput stored;
    private final List<IndexOutput> all;

    Files(final Path dir, final String name) {
      terms = open(dir, name, "tim", "LeitaTerms");
      docs = open(dir, name, "doc", "LeitaDocs");
      positions = open(dir, name, "pos", "LeitaPositions");
      norms = open(dir, name, "nrm", "LeitaNorms");
      docValues = open(dir, name, "dvd", "LeitaDocValues");
      stored = open(dir, name, "fdt", "LeitaStoredFields");
      all = List.of(terms, docs, positions, norms, docValues, stored);
    }

    private static IndexOutput open(
        final Path dir, final String name, final String extension, final String codec) {
      final IndexOutput out = new IndexOutput(dir.resolve(SegmentInfo.fileName(name, extension)));
      CodecUtil.writeHeader(out, codec, 1);
      return out;
    }

    void finish(final boolean sync) {
      for (final IndexOutput out : all) {
        CodecUtil.writeFooter(out);
        if (sync) {
          out.sync();
        }
      }
    }

    @Override
    public void close() {
      all.forEach(IndexOutput::close);
    }
  }

  private static final class FieldWriter {
    private final Files files;
    private final FieldMapping mapping;
    private final List<SegmentReader> sources;
    private final int[][] remap;
    private final int maxDoc;

    FieldWriter(
        final Files files,
        final FieldMapping mapping,
        final List<SegmentReader> sources,
        final int[][] remap,
        final int maxDoc) {
      this.files = files;
      this.mapping = mapping;
      this.sources = sources;
      this.remap = remap;
      this.maxDoc = maxDoc;
    }

    SegmentInfo.FieldInfo write() {
      final FieldType type = mapping.type();
      if (!type.hasPostings()) {
        return writeNumeric();
      }
      final int[][] ordinalMaps = new int[sources.size()][];
      final TermDictionaryWriter.FieldDictionary dictionary = writeTerms(ordinalMaps);
      if (type.hasNorms()) {
        return writeNorms(dictionary);
      }
      return writeOrdinals(dictionary, ordinalMaps);
    }

    private FieldReader fieldOf(final int source) {
      return sources.get(source).field(mapping.name());
    }

    private static final class Cursor {
      final int source;
      final TermsEnum terms;
      String term;
      int ord;

      Cursor(final int source, final TermsEnum terms) {
        this.source = source;
        this.terms = terms;
      }
    }

    private TermDictionaryWriter.FieldDictionary writeTerms(final int[][] ordinalMaps) {
      final boolean positions = mapping.type().hasPositions();
      final PriorityQueue<Cursor> queue =
          new PriorityQueue<>(
              Comparator.<Cursor, String>comparing(c -> c.term, TermOrder.COMPARATOR)
                  .thenComparingInt(c -> c.source));
      for (int i = 0; i < sources.size(); i++) {
        final FieldReader field = fieldOf(i);
        if (field == null) {
          continue;
        }
        ordinalMaps[i] = new int[(int) field.terms().size()];
        Arrays.fill(ordinalMaps[i], -1);
        final Cursor cursor = new Cursor(i, field.terms().iterator());
        if (cursor.terms.next()) {
          cursor.term = cursor.terms.term();
          queue.add(cursor);
        }
      }
      final TermDictionaryWriter dictionary = new TermDictionaryWriter(files.terms);
      final PostingsWriter postingsWriter =
          new PostingsWriter(files.docs, positions ? files.positions : null);
      dictionary.startField();
      int newOrdinal = 0;
      final List<Cursor> group = new ArrayList<>();
      while (!queue.isEmpty()) {
        final String term = queue.peek().term;
        group.clear();
        while (!queue.isEmpty() && queue.peek().term.equals(term)) {
          group.add(queue.poll());
        }
        boolean started = false;
        for (final Cursor cursor : group) {
          final PostingsEnum postings = cursor.terms.postings(positions);
          final int[] map = remap[cursor.source];
          for (int doc = postings.nextDoc();
              doc != PostingsEnum.NO_MORE_DOCS;
              doc = postings.nextDoc()) {
            if (map[doc] < 0) {
              continue;
            }
            if (!started) {
              postingsWriter.startTerm();
              started = true;
            }
            final int freq = postings.freq();
            postingsWriter.addDoc(map[doc], freq);
            if (positions) {
              for (int p = 0; p < freq; p++) {
                postingsWriter.addPosition(postings.nextPosition());
              }
            }
          }
        }
        if (started) {
          final TermMeta meta = postingsWriter.finishTerm();
          dictionary.addTerm(term, meta);
          for (final Cursor cursor : group) {
            ordinalMaps[cursor.source][cursor.ord] = newOrdinal;
          }
          newOrdinal++;
        }
        for (final Cursor cursor : group) {
          if (cursor.terms.next()) {
            cursor.ord++;
            cursor.term = cursor.terms.term();
            queue.add(cursor);
          }
        }
      }
      return dictionary.finishField();
    }

    private SegmentInfo.FieldInfo writeNorms(
        final TermDictionaryWriter.FieldDictionary dictionary) {
      final int[] lengths = new int[maxDoc];
      for (int i = 0; i < sources.size(); i++) {
        final FieldReader field = fieldOf(i);
        if (field == null) {
          continue;
        }
        final Norms norms = field.norms();
        for (int doc = 0; doc < remap[i].length; doc++) {
          if (remap[i][doc] >= 0) {
            lengths[remap[i][doc]] = norms.length(doc);
          }
        }
      }
      int docCount = 0;
      long sumLength = 0;
      for (final int length : lengths) {
        if (length > 0) {
          docCount++;
          sumLength += length;
        }
      }
      final long normsStart = NormsFormat.write(files.norms, lengths);
      return new SegmentInfo.FieldInfo(mapping, docCount, sumLength, dictionary, normsStart, -1);
    }

    private SegmentInfo.FieldInfo writeOrdinals(
        final TermDictionaryWriter.FieldDictionary dictionary, final int[][] ordinalMaps) {
      final DocValuesFormat.OrdinalWriter writer = new DocValuesFormat.OrdinalWriter();
      int docCount = 0;
      for (int i = 0; i < sources.size(); i++) {
        final FieldReader field = fieldOf(i);
        final SortedSetDocValues values = field == null ? null : field.sortedValues();
        for (int doc = 0; doc < remap[i].length; doc++) {
          if (remap[i][doc] < 0) {
            continue;
          }
          final int count = values == null ? 0 : values.count(doc);
          final int[] ordinals = new int[count];
          for (int k = 0; k < count; k++) {
            ordinals[k] = ordinalMaps[i][(int) values.ord(doc, k)];
          }
          writer.addDoc(ordinals);
          docCount += count > 0 ? 1 : 0;
        }
      }
      return new SegmentInfo.FieldInfo(
          mapping, docCount, 0, dictionary, -1, writer.write(files.docValues));
    }

    private SegmentInfo.FieldInfo writeNumeric() {
      final DocValuesFormat.NumericWriter writer = new DocValuesFormat.NumericWriter();
      int docCount = 0;
      for (int i = 0; i < sources.size(); i++) {
        final FieldReader field = fieldOf(i);
        final NumericDocValues values = field == null ? null : field.numericValues();
        for (int doc = 0; doc < remap[i].length; doc++) {
          if (remap[i][doc] < 0) {
            continue;
          }
          final int count = values == null ? 0 : values.count(doc);
          final long[] copy = new long[count];
          for (int k = 0; k < count; k++) {
            copy[k] = values.value(doc, k);
          }
          writer.addDoc(copy);
          docCount += count > 0 ? 1 : 0;
        }
      }
      return new SegmentInfo.FieldInfo(
          mapping, docCount, 0, null, -1, writer.write(files.docValues));
    }
  }
}
