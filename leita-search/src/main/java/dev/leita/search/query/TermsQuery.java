package dev.leita.search.query;

import java.util.List;

/** Matches documents having any of the values; every match scores 1. */
public record TermsQuery(String field, List<Object> values) implements Query {

  public TermsQuery {
    values = List.copyOf(values);
  }
}
