package dev.leita.search.agg;

import java.util.List;

public sealed interface AggregationResult {

  record Bucket(Object key, long docCount) {}

  record TermsResult(List<Bucket> buckets, long sumOtherDocCount) implements AggregationResult {}

  record RangeResult(List<Bucket> buckets) implements AggregationResult {}

  record HistogramResult(List<Bucket> buckets) implements AggregationResult {}

  /** Min, max and avg are null when no value was seen. */
  record StatsResult(long count, Double min, Double max, double sum, Double avg)
      implements AggregationResult {}
}
