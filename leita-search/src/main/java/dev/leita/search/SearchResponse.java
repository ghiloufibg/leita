package dev.leita.search;

import dev.leita.search.agg.AggregationResult;
import java.util.List;
import java.util.Map;

public record SearchResponse(
    long totalHits, List<Hit> hits, Map<String, AggregationResult> aggregations, long tookMillis) {

  /** The score is NaN when the request sorted by a field, so it was never computed. */
  public record Hit(
      String id,
      double score,
      List<Object> sortValues,
      Map<String, Object> source,
      Map<String, List<String>> highlight) {}
}
