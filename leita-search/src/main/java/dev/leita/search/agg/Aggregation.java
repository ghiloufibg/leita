package dev.leita.search.agg;

import java.util.List;

public sealed interface Aggregation {

  String field();

  record TermsAggregation(String field, int size) implements Aggregation {

    public static final int DEFAULT_SIZE = 10;
  }

  /** Buckets include the lower bound and exclude the upper one; either may be null. */
  record RangeAggregation(String field, List<Range> ranges) implements Aggregation {

    public RangeAggregation {
      ranges = List.copyOf(ranges);
    }

    public record Range(String key, Double from, Double to) {}
  }

  record HistogramAggregation(String field, double interval, double offset)
      implements Aggregation {}

  record StatsAggregation(String field) implements Aggregation {}
}
