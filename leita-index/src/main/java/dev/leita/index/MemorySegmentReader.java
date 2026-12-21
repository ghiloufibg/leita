package dev.leita.index;

import dev.leita.codec.Norms;
import dev.leita.codec.NumericDocValues;
import dev.leita.codec.PostingsEnum;
import dev.leita.codec.SortedSetDocValues;
import dev.leita.codec.Terms;
import dev.leita.codec.TermsEnum;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.TermOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable view over a frozen {@link MemoryIndex}. */
final class MemorySegmentReader implements SegmentReader {

  private final String name;
  private final int maxDoc;
  private final Map<String, FieldReader> fields = new LinkedHashMap<>();
  private final List<Map<String, Object>> sources;
  private final LiveDocs liveDocs;

  MemorySegmentReader(
      final String name,
      final int maxDoc,
      final Map<String, MemoryIndex.Field> source,
      final List<Map<String, Object>> sources,
      final LiveDocs liveDocs) {
    this.name = name;
    this.maxDoc = maxDoc;
    this.sources = sources;
    this.liveDocs = liveDocs;
    for (final Map.Entry<String, MemoryIndex.Field> entry : source.entrySet()) {
      fields.put(entry.getKey(), new MemFieldReader(entry.getValue(), maxDoc));
    }
  }

  @Override
  public String name() {
    return name;
  }

  @Override
  public int maxDoc() {
    return maxDoc;
  }

  @Override
  public LiveDocs liveDocs() {
    return liveDocs;
  }

  @Override
  public FieldReader field(final String fieldName) {
    return fields.get(fieldName);
  }

  @Override
  public Set<String> fieldNames() {
    return Collections.unmodifiableSet(fields.keySet());
  }

  @Override
  public Map<String, Object> source(final int doc) {
    return sources.get(doc);
  }

  private static final class MemFieldReader implements FieldReader {

    private final FieldMapping mapping;
    private final int docCount;
    private final long sumLength;
    private final MemTerms terms;
    private final Norms norms;
    private final NumericDocValues numeric;
    private final SortedSetDocValues sorted;

    MemFieldReader(final MemoryIndex.Field field, final int maxDoc) {
      this.mapping = field.mapping;
      this.docCount = field.docCount;
      this.sumLength = field.sumLength;
      if (mapping.type().hasPostings()) {
        this.terms = new MemTerms(field, mapping.type().hasPositions());
        this.norms = mapping.type().hasNorms() ? buildNorms(field, maxDoc) : null;
        this.sorted = mapping.type() == FieldType.KEYWORD ? buildSorted(terms, maxDoc) : null;
        this.numeric = null;
      } else {
        this.terms = null;
        this.norms = null;
        this.sorted = null;
        this.numeric = buildNumeric(field, maxDoc);
      }
    }

    private static Norms buildNorms(final MemoryIndex.Field field, final int maxDoc) {
      final int[] lengths = Arrays.copyOf(field.norms.toArray(), maxDoc);
      return doc -> lengths[doc];
    }

    private static NumericDocValues buildNumeric(final MemoryIndex.Field field, final int maxDoc) {
      final long[][] values = new long[maxDoc][];
      for (int doc = 0; doc < field.numbers.size(); doc++) {
        values[doc] = field.numbers.get(doc);
      }
      return new NumericDocValues() {
        @Override
        public int count(final int doc) {
          return values[doc] == null ? 0 : values[doc].length;
        }

        @Override
        public long value(final int doc, final int index) {
          return values[doc][index];
        }
      };
    }

    private static SortedSetDocValues buildSorted(final MemTerms terms, final int maxDoc) {
      final int[] offsets = new int[maxDoc + 1];
      for (final MemoryIndex.Postings postings : terms.postings) {
        for (int i = 0; i < postings.docs.size(); i++) {
          offsets[postings.docs.get(i) + 1]++;
        }
      }
      for (int doc = 0; doc < maxDoc; doc++) {
        offsets[doc + 1] += offsets[doc];
      }
      final int[] ords = new int[offsets[maxDoc]];
      final int[] cursor = Arrays.copyOf(offsets, maxDoc);
      for (int ord = 0; ord < terms.postings.length; ord++) {
        final MemoryIndex.Postings postings = terms.postings[ord];
        for (int i = 0; i < postings.docs.size(); i++) {
          ords[cursor[postings.docs.get(i)]++] = ord;
        }
      }
      return new SortedSetDocValues() {
        @Override
        public int count(final int doc) {
          return offsets[doc + 1] - offsets[doc];
        }

        @Override
        public long ord(final int doc, final int index) {
          return ords[offsets[doc] + index];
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

  private static final class MemTerms implements Terms {

    private final String[] terms;
    private final MemoryIndex.Postings[] postings;
    private final boolean positions;

    MemTerms(final MemoryIndex.Field field, final boolean positions) {
      this.terms = field.terms.keySet().toArray(new String[0]);
      this.postings = field.terms.values().toArray(new MemoryIndex.Postings[0]);
      this.positions = positions;
    }

    @Override
    public long size() {
      return terms.length;
    }

    @Override
    public String termAt(final long ord) {
      return terms[(int) ord];
    }

    @Override
    public TermsEnum iterator() {
      return new TermsEnum() {
        private int ord = -1;

        @Override
        public SeekStatus seekCeil(final String term) {
          int low = 0;
          int high = terms.length - 1;
          while (low <= high) {
            final int mid = (low + high) >>> 1;
            final int cmp = TermOrder.compare(terms[mid], term);
            if (cmp < 0) {
              low = mid + 1;
            } else if (cmp > 0) {
              high = mid - 1;
            } else {
              ord = mid;
              return SeekStatus.FOUND;
            }
          }
          ord = low;
          return low >= terms.length ? SeekStatus.END : SeekStatus.NOT_FOUND;
        }

        @Override
        public boolean next() {
          if (ord + 1 >= terms.length) {
            ord = terms.length;
            return false;
          }
          ord++;
          return true;
        }

        @Override
        public String term() {
          return terms[ord];
        }

        @Override
        public int docFreq() {
          return postings[ord].docs.size();
        }

        @Override
        public long totalTermFreq() {
          return postings[ord].totalTermFreq;
        }

        @Override
        public PostingsEnum postings(final boolean withPositions) {
          return new MemPostingsEnum(postings[ord], positions && withPositions);
        }
      };
    }
  }

  private static final class MemPostingsEnum implements PostingsEnum {

    private final int[] docs;
    private final int[] freqs;
    private final int[] positions;
    private final boolean hasPositions;
    private int index = -1;
    private int doc = -1;
    private int positionBase;
    private int positionsRead;

    MemPostingsEnum(final MemoryIndex.Postings source, final boolean hasPositions) {
      this.docs = source.docs.toArray();
      this.freqs = source.freqs.toArray();
      this.hasPositions = hasPositions;
      this.positions = hasPositions ? source.positions.toArray() : null;
    }

    @Override
    public int docId() {
      return doc;
    }

    @Override
    public int nextDoc() {
      if (doc == NO_MORE_DOCS) {
        return NO_MORE_DOCS;
      }
      if (hasPositions && index >= 0) {
        positionBase += freqs[index];
      }
      index++;
      positionsRead = 0;
      doc = index < docs.length ? docs[index] : NO_MORE_DOCS;
      return doc;
    }

    @Override
    public int advance(final int target) {
      while (doc < target) {
        if (nextDoc() == NO_MORE_DOCS) {
          break;
        }
      }
      return doc;
    }

    @Override
    public int freq() {
      return freqs[index];
    }

    @Override
    public int nextPosition() {
      if (!hasPositions || positionsRead >= freqs[index]) {
        throw new IllegalStateException("no more positions");
      }
      return positions[positionBase + positionsRead++];
    }

    @Override
    public long cost() {
      return docs.length;
    }
  }
}
