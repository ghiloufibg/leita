package dev.leita.search.query;

/**
 * Terms within the edit distance (insert, delete, substitute, swap adjacent); maxEdits -1 is AUTO.
 */
public record FuzzyQuery(String field, String value, int maxEdits) implements Query {

  public static final int AUTO = -1;

  public int resolvedMaxEdits() {
    if (maxEdits != AUTO) {
      return maxEdits;
    }
    final int length = value.length();
    if (length <= 2) {
      return 0;
    }
    return length <= 5 ? 1 : 2;
  }
}
