package dev.leita.search.reference;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.search.SearchResponse;
import dev.leita.search.agg.AggregationResult;
import java.util.List;
import java.util.Map;

/**
 * Asserts that an engine response equals the oracle response: docs, order, scores, aggregations.
 */
public final class ResultComparator {

  private static final double TOLERANCE = 1e-9;

  private ResultComparator() {}

  public static void assertSame(
      final SearchResponse expected, final SearchResponse actual, final String context) {
    assertThat(actual.totalHits()).as("total hits for %s", context).isEqualTo(expected.totalHits());
    assertThat(actual.hits().stream().map(SearchResponse.Hit::id).toList())
        .as("hit ids for %s", context)
        .isEqualTo(expected.hits().stream().map(SearchResponse.Hit::id).toList());
    for (int i = 0; i < expected.hits().size(); i++) {
      final SearchResponse.Hit want = expected.hits().get(i);
      final SearchResponse.Hit got = actual.hits().get(i);
      assertClose(want.score(), got.score(), "score of " + want.id() + " for " + context);
      assertThat(got.sortValues().size()).isEqualTo(want.sortValues().size());
      for (int k = 0; k < want.sortValues().size(); k++) {
        assertValue(want.sortValues().get(k), got.sortValues().get(k), "sort value for " + context);
      }
      assertThat(normalize(got.source()))
          .as("source of %s", want.id())
          .isEqualTo(normalize(want.source()));
    }
    assertThat(actual.aggregations().keySet()).isEqualTo(expected.aggregations().keySet());
    for (final String name : expected.aggregations().keySet()) {
      assertAggregation(
          expected.aggregations().get(name), actual.aggregations().get(name), context);
    }
  }

  /** Stored documents return every integer as a long and every float as a double. */
  private static Object normalize(final Object value) {
    return switch (value) {
      case null -> null;
      case Integer i -> i.longValue();
      case Float f -> f.doubleValue();
      case Map<?, ?> map -> {
        final Map<String, Object> out = new java.util.LinkedHashMap<>();
        map.forEach((k, v) -> out.put(String.valueOf(k), normalize(v)));
        yield out;
      }
      case List<?> list -> list.stream().map(ResultComparator::normalize).toList();
      default -> value;
    };
  }

  private static void assertClose(final double want, final double got, final String what) {
    if (Double.isNaN(want)) {
      assertThat(got).as(what).isNaN();
      return;
    }
    assertThat(Math.abs(want - got))
        .as("%s: expected %s but was %s", what, want, got)
        .isLessThanOrEqualTo(TOLERANCE * Math.max(1.0, Math.max(Math.abs(want), Math.abs(got))));
  }

  private static void assertValue(final Object want, final Object got, final String what) {
    if (want instanceof Double d && got instanceof Double g) {
      assertClose(d, g, what);
    } else {
      assertThat(got).as(what).isEqualTo(want);
    }
  }

  private static void assertAggregation(
      final AggregationResult want, final AggregationResult got, final String context) {
    assertThat(got.getClass()).isEqualTo(want.getClass());
    switch (want) {
      case AggregationResult.TermsResult terms -> {
        assertBuckets(terms.buckets(), ((AggregationResult.TermsResult) got).buckets(), context);
        assertThat(((AggregationResult.TermsResult) got).sumOtherDocCount())
            .isEqualTo(terms.sumOtherDocCount());
      }
      case AggregationResult.RangeResult range ->
          assertBuckets(range.buckets(), ((AggregationResult.RangeResult) got).buckets(), context);
      case AggregationResult.HistogramResult histogram ->
          assertBuckets(
              histogram.buckets(), ((AggregationResult.HistogramResult) got).buckets(), context);
      case AggregationResult.StatsResult stats -> {
        final AggregationResult.StatsResult actual = (AggregationResult.StatsResult) got;
        assertThat(actual.count()).isEqualTo(stats.count());
        assertValue(stats.min(), actual.min(), "min " + context);
        assertValue(stats.max(), actual.max(), "max " + context);
        assertClose(stats.sum(), actual.sum(), "sum " + context);
        if (stats.avg() != null) {
          assertClose(stats.avg(), actual.avg(), "avg " + context);
        }
      }
    }
  }

  private static void assertBuckets(
      final List<AggregationResult.Bucket> want,
      final List<AggregationResult.Bucket> got,
      final String context) {
    assertThat(got).as("buckets for %s", context).hasSameSizeAs(want);
    for (int i = 0; i < want.size(); i++) {
      assertValue(want.get(i).key(), got.get(i).key(), "bucket key for " + context);
      assertThat(got.get(i).docCount())
          .as("bucket count for %s", context)
          .isEqualTo(want.get(i).docCount());
    }
  }

  public static void assertSameSources(
      final Map<String, Object> want, final Map<String, Object> got) {
    assertThat(got).isEqualTo(want);
  }
}
