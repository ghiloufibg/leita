package dev.leita.search.query;

/** Either bound may be null for an open end. */
public record RangeQuery(String field, Bound lower, Bound upper) implements Query {

  public record Bound(Object value, boolean inclusive) {}
}
