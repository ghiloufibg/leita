package dev.leita.search.query;

import java.util.List;

/**
 * Must and should clauses add their scores; filter and must_not never score. With no positive
 * clause the query matches everything (score 1) before must_not is applied. By default at least one
 * should clause must match when there is no must or filter clause, otherwise none is needed.
 */
public record BoolQuery(
    List<Query> must,
    List<Query> should,
    List<Query> filter,
    List<Query> mustNot,
    int minimumShouldMatch)
    implements Query {

  public static final int DEFAULT_MINIMUM_SHOULD_MATCH = -1;

  public BoolQuery {
    must = List.copyOf(must);
    should = List.copyOf(should);
    filter = List.copyOf(filter);
    mustNot = List.copyOf(mustNot);
  }

  public int effectiveMinimumShouldMatch() {
    if (minimumShouldMatch != DEFAULT_MINIMUM_SHOULD_MATCH) {
      return minimumShouldMatch;
    }
    return must.isEmpty() && filter.isEmpty() && !should.isEmpty() ? 1 : 0;
  }

  public boolean hasPositiveClause() {
    return !must.isEmpty() || !should.isEmpty() || !filter.isEmpty();
  }

  public static BoolQuery must(final Query... clauses) {
    return new BoolQuery(
        List.of(clauses), List.of(), List.of(), List.of(), DEFAULT_MINIMUM_SHOULD_MATCH);
  }

  public static BoolQuery should(final Query... clauses) {
    return new BoolQuery(
        List.of(), List.of(clauses), List.of(), List.of(), DEFAULT_MINIMUM_SHOULD_MATCH);
  }
}
