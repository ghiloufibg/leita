package dev.leita.search.exec;

import dev.leita.codec.NumericDocValues;
import dev.leita.codec.SortedSetDocValues;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.FieldValues;
import dev.leita.core.LeitaQueryException;
import dev.leita.core.Mapping;
import dev.leita.core.TermOrder;
import dev.leita.index.FieldReader;
import dev.leita.index.SegmentReader;
import dev.leita.index.SegmentReaders;
import dev.leita.search.SortSpec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The sort keys of a request. Keys are Double (score), String (keyword, id) or Long (encoded
 * numeric); a null key means the document has no value and sorts last in either direction.
 */
final class SortKeys {

  private final List<SortSpec> specs;
  private final List<FieldMapping> mappings;

  private SortKeys(final List<SortSpec> specs, final List<FieldMapping> mappings) {
    this.specs = specs;
    this.mappings = mappings;
  }

  static SortKeys resolve(final List<SortSpec> specs, final Mapping mapping) {
    final List<FieldMapping> mappings = new ArrayList<>();
    for (final SortSpec spec : specs) {
      if (spec.isScore() || SortSpec.ID.equals(spec.field())) {
        mappings.add(null);
        continue;
      }
      final FieldMapping field = mapping.get(spec.field());
      if (field == null) {
        throw new LeitaQueryException(
            "no mapping found for field [" + spec.field() + "] to sort on");
      }
      if (field.type() == FieldType.TEXT) {
        throw new LeitaQueryException(
            "cannot sort on text field ["
                + field.name()
                + "], use ["
                + field.name()
                + FieldMapping.KEYWORD_SUFFIX
                + "]");
      }
      mappings.add(field);
    }
    return new SortKeys(List.copyOf(specs), mappings);
  }

  boolean needsScore() {
    return specs.stream().anyMatch(SortSpec::isScore);
  }

  boolean isScoreOnly() {
    return specs.size() == 1 && specs.get(0).isScore() && !specs.get(0).ascending();
  }

  Comparator<ScoredDoc> comparator() {
    return (a, b) -> {
      for (int i = 0; i < specs.size(); i++) {
        final int cmp = compareKey(a.keys[i], b.keys[i], specs.get(i).ascending());
        if (cmp != 0) {
          return cmp;
        }
      }
      return TermOrder.compare(a.id(), b.id());
    };
  }

  private static int compareKey(final Object a, final Object b, final boolean ascending) {
    if (a == null || b == null) {
      return a == b ? 0 : (a == null ? 1 : -1);
    }
    final int cmp =
        switch (a) {
          case Double d -> Double.compare(d, (Double) b);
          case Long l -> Long.compare(l, (Long) b);
          default -> TermOrder.compare((String) a, (String) b);
        };
    return ascending ? cmp : -cmp;
  }

  /** The values reported in the response, decoded from the internal keys. */
  List<Object> externalValues(final Object[] keys) {
    final List<Object> values = new ArrayList<>();
    for (int i = 0; i < keys.length; i++) {
      final FieldMapping field = mappings.get(i);
      if (keys[i] != null && field != null && field.type().isNumeric()) {
        values.add(FieldValues.decodeNumeric(field.type(), (Long) keys[i]));
      } else {
        values.add(keys[i]);
      }
    }
    return values;
  }

  SegmentKeys forSegment(final SegmentReader reader) {
    final List<KeySource> sources = new ArrayList<>();
    for (int i = 0; i < specs.size(); i++) {
      sources.add(keySource(specs.get(i), mappings.get(i), reader));
    }
    return new SegmentKeys(sources);
  }

  private static KeySource keySource(
      final SortSpec spec, final FieldMapping mapping, final SegmentReader reader) {
    if (spec.isScore()) {
      return (doc, score) -> score;
    }
    if (SortSpec.ID.equals(spec.field())) {
      return (doc, score) -> SegmentReaders.id(reader, doc);
    }
    final FieldReader field = reader.field(mapping.name());
    if (field == null) {
      return (doc, score) -> null;
    }
    final boolean ascending = spec.ascending();
    if (mapping.type() == FieldType.KEYWORD) {
      final SortedSetDocValues values = field.sortedValues();
      return (doc, score) -> {
        final int count = values.count(doc);
        return count == 0 ? null : values.lookupOrd(values.ord(doc, ascending ? 0 : count - 1));
      };
    }
    final NumericDocValues values = field.numericValues();
    return (doc, score) -> {
      final int count = values.count(doc);
      return count == 0 ? null : (Object) values.value(doc, ascending ? 0 : count - 1);
    };
  }

  private interface KeySource {
    Object key(int doc, double score);
  }

  static final class SegmentKeys {

    private final List<KeySource> sources;

    private SegmentKeys(final List<KeySource> sources) {
      this.sources = sources;
    }

    Object[] keys(final int doc, final double score) {
      final Object[] keys = new Object[sources.size()];
      for (int i = 0; i < keys.length; i++) {
        keys[i] = sources.get(i).key(doc, score);
      }
      return keys;
    }
  }
}
