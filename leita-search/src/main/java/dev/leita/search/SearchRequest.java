package dev.leita.search;

import dev.leita.search.agg.Aggregation;
import dev.leita.search.query.MatchAllQuery;
import dev.leita.search.query.Query;
import java.util.List;
import java.util.Map;

/** From and size are validated by the searcher; an empty sort list means sort by score. */
public record SearchRequest(
    Query query,
    int from,
    int size,
    List<SortSpec> sort,
    Map<String, Aggregation> aggregations,
    HighlightSpec highlight,
    boolean fetchSource) {

  public static final int DEFAULT_SIZE = 10;
  public static final int MAX_WINDOW = 100_000;

  public SearchRequest {
    sort = List.copyOf(sort);
    aggregations = Map.copyOf(aggregations);
  }

  public static SearchRequest of(final Query query) {
    return new SearchRequest(query, 0, DEFAULT_SIZE, List.of(), Map.of(), null, true);
  }

  public static SearchRequest matchAll() {
    return of(new MatchAllQuery());
  }

  public SearchRequest withPage(final int newFrom, final int newSize) {
    return new SearchRequest(query, newFrom, newSize, sort, aggregations, highlight, fetchSource);
  }

  public SearchRequest withSort(final List<SortSpec> newSort) {
    return new SearchRequest(query, from, size, newSort, aggregations, highlight, fetchSource);
  }

  public SearchRequest withAggregations(final Map<String, Aggregation> newAggregations) {
    return new SearchRequest(query, from, size, sort, newAggregations, highlight, fetchSource);
  }

  public SearchRequest withHighlight(final HighlightSpec newHighlight) {
    return new SearchRequest(query, from, size, sort, aggregations, newHighlight, fetchSource);
  }
}
