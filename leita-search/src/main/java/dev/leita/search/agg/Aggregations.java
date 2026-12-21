package dev.leita.search.agg;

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
import dev.leita.search.agg.Aggregation.HistogramAggregation;
import dev.leita.search.agg.Aggregation.RangeAggregation;
import dev.leita.search.agg.Aggregation.StatsAggregation;
import dev.leita.search.agg.Aggregation.TermsAggregation;
import dev.leita.search.agg.AggregationResult.Bucket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Computes aggregations from doc values: one collector per segment, then a merge of partials. */
public final class Aggregations {

  public static final int MAX_HISTOGRAM_BUCKETS = 100_000;
  private static final int DENSE_ORDINAL_LIMIT = 1_000_000;

  /** Receives every matching live document of one segment. */
  public interface Collector {
    void collect(int doc);

    Object partial();
  }

  private Aggregations() {}

  public static FieldMapping validate(final Aggregation aggregation, final Mapping mapping) {
    final FieldMapping field = mapping.get(aggregation.field());
    if (field == null) {
      throw new LeitaQueryException("aggregation on unknown field [" + aggregation.field() + "]");
    }
    switch (aggregation) {
      case TermsAggregation terms -> {
        if (terms.size() <= 0) {
          throw new LeitaQueryException("terms aggregation size must be positive");
        }
        if (field.type() == FieldType.TEXT) {
          throw new LeitaQueryException(
              "terms aggregation is not supported on text field ["
                  + field.name()
                  + "], use ["
                  + field.name()
                  + FieldMapping.KEYWORD_SUFFIX
                  + "]");
        }
      }
      case RangeAggregation range -> requireNumeric(field, "range", range);
      case HistogramAggregation histogram -> {
        requireNumeric(field, "histogram", histogram);
        if (!(histogram.interval() > 0) || Double.isInfinite(histogram.interval())) {
          throw new LeitaQueryException("histogram interval must be a positive number");
        }
      }
      case StatsAggregation stats -> requireNumeric(field, "stats", stats);
    }
    return field;
  }

  private static void requireNumeric(
      final FieldMapping field, final String type, final Aggregation aggregation) {
    if (!field.type().isNumeric()) {
      throw new LeitaQueryException(
          type
              + " aggregation requires a numeric or date field, but ["
              + field.name()
              + "] is "
              + field.type().externalName());
    }
  }

  public static Collector collector(
      final Aggregation aggregation, final FieldMapping mapping, final SegmentReader reader) {
    final FieldReader field = reader.field(mapping.name());
    return switch (aggregation) {
      case TermsAggregation terms -> termsCollector(mapping, field);
      case RangeAggregation range -> rangeCollector(range, mapping, field);
      case HistogramAggregation histogram -> histogramCollector(histogram, mapping, field);
      case StatsAggregation stats -> statsCollector(mapping, field);
    };
  }

  public static AggregationResult merge(
      final Aggregation aggregation, final FieldMapping mapping, final List<Object> partials) {
    return switch (aggregation) {
      case TermsAggregation terms -> mergeTerms(terms, partials);
      case RangeAggregation range -> mergeRange(range, mapping, partials);
      case HistogramAggregation histogram -> mergeHistogram(histogram, mapping, partials);
      case StatsAggregation stats -> mergeStats(partials);
    };
  }

  private static double decode(final FieldType type, final long encoded) {
    return type == FieldType.DOUBLE ? FieldValues.sortableToDouble(encoded) : (double) encoded;
  }

  // ---- terms

  private static Collector termsCollector(final FieldMapping mapping, final FieldReader field) {
    if (field == null) {
      return emptyCollector(new HashMap<Object, Long>());
    }
    if (mapping.type() == FieldType.KEYWORD) {
      return keywordTerms(field.sortedValues());
    }
    return numericTerms(mapping.type(), field.numericValues());
  }

  private static Collector emptyCollector(final Object partial) {
    return new Collector() {
      @Override
      public void collect(final int doc) {}

      @Override
      public Object partial() {
        return partial;
      }
    };
  }

  private static Collector keywordTerms(final SortedSetDocValues values) {
    final boolean dense = values.valueCount() <= DENSE_ORDINAL_LIMIT;
    final long[] denseCounts = dense ? new long[(int) values.valueCount()] : null;
    final Map<Long, Long> sparseCounts = dense ? null : new HashMap<>();
    return new Collector() {
      @Override
      public void collect(final int doc) {
        final int count = values.count(doc);
        for (int i = 0; i < count; i++) {
          final long ord = values.ord(doc, i);
          if (dense) {
            denseCounts[(int) ord]++;
          } else {
            sparseCounts.merge(ord, 1L, Long::sum);
          }
        }
      }

      @Override
      public Object partial() {
        final Map<Object, Long> result = new HashMap<>();
        if (dense) {
          for (int ord = 0; ord < denseCounts.length; ord++) {
            if (denseCounts[ord] > 0) {
              result.put(values.lookupOrd(ord), denseCounts[ord]);
            }
          }
        } else {
          sparseCounts.forEach((ord, count) -> result.put(values.lookupOrd(ord), count));
        }
        return result;
      }
    };
  }

  private static Collector numericTerms(final FieldType type, final NumericDocValues values) {
    final Map<Long, Long> counts = new HashMap<>();
    return new Collector() {
      @Override
      public void collect(final int doc) {
        final int count = values.count(doc);
        for (int i = 0; i < count; i++) {
          final long value = values.value(doc, i);
          if (i == 0 || value != values.value(doc, i - 1)) {
            counts.merge(value, 1L, Long::sum);
          }
        }
      }

      @Override
      public Object partial() {
        final Map<Object, Long> result = new HashMap<>();
        counts.forEach(
            (encoded, count) -> result.put(FieldValues.decodeNumeric(type, encoded), count));
        return result;
      }
    };
  }

  @SuppressWarnings("unchecked")
  private static AggregationResult mergeTerms(
      final TermsAggregation aggregation, final List<Object> partials) {
    final Map<Object, Long> totals = new HashMap<>();
    for (final Object partial : partials) {
      ((Map<Object, Long>) partial).forEach((key, count) -> totals.merge(key, count, Long::sum));
    }
    final List<Map.Entry<Object, Long>> entries = new ArrayList<>(totals.entrySet());
    entries.sort(
        (a, b) -> {
          final int byCount = Long.compare(b.getValue(), a.getValue());
          return byCount != 0 ? byCount : compareKeys(a.getKey(), b.getKey());
        });
    final List<Bucket> buckets = new ArrayList<>();
    long other = 0;
    for (int i = 0; i < entries.size(); i++) {
      if (i < aggregation.size()) {
        buckets.add(new Bucket(entries.get(i).getKey(), entries.get(i).getValue()));
      } else {
        other += entries.get(i).getValue();
      }
    }
    return new AggregationResult.TermsResult(buckets, other);
  }

  @SuppressWarnings("unchecked")
  private static int compareKeys(final Object a, final Object b) {
    if (a instanceof String sa && b instanceof String sb) {
      return TermOrder.compare(sa, sb);
    }
    return ((Comparable<Object>) a).compareTo(b);
  }

  // ---- range

  private static Collector rangeCollector(
      final RangeAggregation aggregation, final FieldMapping mapping, final FieldReader field) {
    final long[] counts = new long[aggregation.ranges().size()];
    if (field == null) {
      return emptyCollector(counts);
    }
    final NumericDocValues values = field.numericValues();
    final FieldType type = mapping.type();
    return new Collector() {
      @Override
      public void collect(final int doc) {
        final int valueCount = values.count(doc);
        for (int r = 0; r < counts.length; r++) {
          final RangeAggregation.Range range = aggregation.ranges().get(r);
          for (int i = 0; i < valueCount; i++) {
            final double value = decode(type, values.value(doc, i));
            if ((range.from() == null || value >= range.from())
                && (range.to() == null || value < range.to())) {
              counts[r]++;
              break;
            }
          }
        }
      }

      @Override
      public Object partial() {
        return counts;
      }
    };
  }

  private static AggregationResult mergeRange(
      final RangeAggregation aggregation, final FieldMapping mapping, final List<Object> partials) {
    final List<Bucket> buckets = new ArrayList<>();
    for (int r = 0; r < aggregation.ranges().size(); r++) {
      long total = 0;
      for (final Object partial : partials) {
        total += ((long[]) partial)[r];
      }
      buckets.add(new Bucket(rangeKey(aggregation.ranges().get(r)), total));
    }
    return new AggregationResult.RangeResult(buckets);
  }

  private static String rangeKey(final RangeAggregation.Range range) {
    if (range.key() != null) {
      return range.key();
    }
    return (range.from() == null ? "*" : range.from().toString())
        + "-"
        + (range.to() == null ? "*" : range.to().toString());
  }

  // ---- histogram

  private static boolean integralHistogram(
      final HistogramAggregation histogram, final FieldType type) {
    return type != FieldType.DOUBLE
        && histogram.interval() == Math.rint(histogram.interval())
        && histogram.offset() == Math.rint(histogram.offset());
  }

  private static Collector histogramCollector(
      final HistogramAggregation histogram, final FieldMapping mapping, final FieldReader field) {
    final Map<Long, Long> counts = new TreeMap<>();
    if (field == null) {
      return emptyCollector(counts);
    }
    final NumericDocValues values = field.numericValues();
    final FieldType type = mapping.type();
    final boolean integral = integralHistogram(histogram, type);
    final long interval = (long) histogram.interval();
    final long offset = (long) histogram.offset();
    return new Collector() {
      @Override
      public void collect(final int doc) {
        final int valueCount = values.count(doc);
        long previous = Long.MIN_VALUE;
        boolean first = true;
        for (int i = 0; i < valueCount; i++) {
          final long encoded = values.value(doc, i);
          final long index =
              integral
                  ? Math.floorDiv(encoded - offset, interval)
                  : (long)
                      Math.floor(
                          (decode(type, encoded) - histogram.offset()) / histogram.interval());
          if (first || index != previous) {
            counts.merge(index, 1L, Long::sum);
            previous = index;
            first = false;
          }
        }
      }

      @Override
      public Object partial() {
        return counts;
      }
    };
  }

  @SuppressWarnings("unchecked")
  private static AggregationResult mergeHistogram(
      final HistogramAggregation histogram,
      final FieldMapping mapping,
      final List<Object> partials) {
    final TreeMap<Long, Long> totals = new TreeMap<>();
    for (final Object partial : partials) {
      ((Map<Long, Long>) partial).forEach((index, count) -> totals.merge(index, count, Long::sum));
    }
    final List<Bucket> buckets = new ArrayList<>();
    if (!totals.isEmpty()) {
      final long first = totals.firstKey();
      final long last = totals.lastKey();
      if (last - first >= MAX_HISTOGRAM_BUCKETS) {
        throw new LeitaQueryException(
            "histogram would produce more than "
                + MAX_HISTOGRAM_BUCKETS
                + " buckets, use a larger interval");
      }
      final boolean integral = integralHistogram(histogram, mapping.type());
      for (long index = first; index <= last; index++) {
        final Object key =
            integral
                ? (Object) (index * (long) histogram.interval() + (long) histogram.offset())
                : (Object) (index * histogram.interval() + histogram.offset());
        buckets.add(new Bucket(key, totals.getOrDefault(index, 0L)));
      }
    }
    return new AggregationResult.HistogramResult(buckets);
  }

  // ---- stats

  private static Collector statsCollector(final FieldMapping mapping, final FieldReader field) {
    final double[] state = {0, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0};
    if (field == null) {
      return emptyCollector(state);
    }
    final NumericDocValues values = field.numericValues();
    final FieldType type = mapping.type();
    return new Collector() {
      @Override
      public void collect(final int doc) {
        final int count = values.count(doc);
        for (int i = 0; i < count; i++) {
          final double value = decode(type, values.value(doc, i));
          state[0]++;
          state[1] = Math.min(state[1], value);
          state[2] = Math.max(state[2], value);
          state[3] += value;
        }
      }

      @Override
      public Object partial() {
        return state;
      }
    };
  }

  private static AggregationResult mergeStats(final List<Object> partials) {
    long count = 0;
    double min = Double.POSITIVE_INFINITY;
    double max = Double.NEGATIVE_INFINITY;
    double sum = 0;
    for (final Object partial : partials) {
      final double[] state = (double[]) partial;
      count += (long) state[0];
      min = Math.min(min, state[1]);
      max = Math.max(max, state[2]);
      sum += state[3];
    }
    if (count == 0) {
      return new AggregationResult.StatsResult(0, null, null, 0, null);
    }
    return new AggregationResult.StatsResult(count, min, max, sum, sum / count);
  }
}
