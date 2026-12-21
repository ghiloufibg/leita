package dev.leita.index;

import dev.leita.analysis.Token;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.TermOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The indexing buffer: a mutable in-memory inverted index. Calling {@link #reader()} freezes it
 * into an immutable {@link SegmentReader}, which is what gets flushed into an on-disk segment.
 */
public final class MemoryIndex {

  private static final FieldMapping ID_MAPPING =
      new FieldMapping(SegmentReader.ID_FIELD, FieldType.KEYWORD, null, 0);

  static final class Postings {
    final IntList docs = new IntList();
    final IntList freqs = new IntList();
    final IntList positions = new IntList();
    long totalTermFreq;
  }

  static final class Field {
    final FieldMapping mapping;
    final TreeMap<String, Postings> terms = new TreeMap<>(TermOrder.COMPARATOR);
    final IntList norms = new IntList();
    final List<long[]> numbers = new ArrayList<>();
    int docCount;
    long sumLength;

    Field(final FieldMapping mapping) {
      this.mapping = mapping;
    }

    void add(final int doc, final ParsedDocument.Field value) {
      docCount++;
      switch (mapping.type()) {
        case TEXT -> addText(doc, value);
        case KEYWORD -> addKeywords(doc, value);
        default -> addNumbers(doc, value);
      }
    }

    private void addText(final int doc, final ParsedDocument.Field value) {
      final Map<String, IntList> positionsByTerm = new LinkedHashMap<>();
      for (final Token token : value.tokens()) {
        positionsByTerm.computeIfAbsent(token.term(), k -> new IntList()).add(token.position());
      }
      for (final Map.Entry<String, IntList> entry : positionsByTerm.entrySet()) {
        final Postings postings = terms.computeIfAbsent(entry.getKey(), k -> new Postings());
        final IntList positions = entry.getValue();
        postings.docs.add(doc);
        postings.freqs.add(positions.size());
        postings.totalTermFreq += positions.size();
        for (int i = 0; i < positions.size(); i++) {
          postings.positions.add(positions.get(i));
        }
      }
      while (norms.size() < doc) {
        norms.add(0);
      }
      norms.add(value.length());
      sumLength += value.length();
    }

    private void addKeywords(final int doc, final ParsedDocument.Field value) {
      for (final String term : value.terms()) {
        final Postings postings = terms.computeIfAbsent(term, k -> new Postings());
        postings.docs.add(doc);
        postings.freqs.add(1);
        postings.totalTermFreq++;
      }
    }

    private void addNumbers(final int doc, final ParsedDocument.Field value) {
      while (numbers.size() < doc) {
        numbers.add(null);
      }
      numbers.add(value.numbers());
    }
  }

  private final Map<String, Field> fields = new LinkedHashMap<>();
  private final List<Map<String, Object>> sources = new ArrayList<>();
  private final Map<String, Integer> idToDoc = new HashMap<>();
  private final BitSet deleted = new BitSet();
  private boolean frozen;

  public int addDocument(final ParsedDocument document) {
    if (frozen) {
      throw new IllegalStateException("memory index is frozen");
    }
    final int doc = sources.size();
    sources.add(document.source());
    field(ID_MAPPING)
        .add(doc, new ParsedDocument.Field(ID_MAPPING, null, List.of(document.id()), null));
    for (final ParsedDocument.Field value : document.fields().values()) {
      field(value.mapping()).add(doc, value);
    }
    idToDoc.put(document.id(), doc);
    return doc;
  }

  private Field field(final FieldMapping mapping) {
    return fields.computeIfAbsent(mapping.name(), k -> new Field(mapping));
  }

  /** Deletes the live document with the external id, returning true when there was one. */
  public boolean delete(final String id) {
    final Integer doc = idToDoc.remove(id);
    if (doc == null) {
      return false;
    }
    deleted.set(doc);
    return true;
  }

  public boolean contains(final String id) {
    return idToDoc.containsKey(id);
  }

  public Map<String, Object> sourceOf(final String id) {
    final Integer doc = idToDoc.get(id);
    return doc == null ? null : sources.get(doc);
  }

  public int maxDoc() {
    return sources.size();
  }

  public int numDocs() {
    return sources.size() - deleted.cardinality();
  }

  public boolean isEmpty() {
    return sources.isEmpty();
  }

  public SegmentReader reader() {
    return reader("memory");
  }

  public SegmentReader reader(final String segmentName) {
    frozen = true;
    final int maxDoc = sources.size();
    final MutableLiveDocs live = new MutableLiveDocs(maxDoc);
    for (int doc = deleted.nextSetBit(0); doc >= 0; doc = deleted.nextSetBit(doc + 1)) {
      live.delete(doc);
    }
    return new MemorySegmentReader(
        segmentName, maxDoc, fields, List.copyOf(sources), live.snapshot());
  }
}
