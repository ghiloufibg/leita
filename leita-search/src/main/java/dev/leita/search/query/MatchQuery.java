package dev.leita.search.query;

/** Analyzes the text with the field analyzer and combines the resulting terms. */
public record MatchQuery(String field, String text, Operator operator) implements Query {

  public enum Operator {
    OR,
    AND
  }

  public MatchQuery(final String field, final String text) {
    this(field, text, Operator.OR);
  }
}
