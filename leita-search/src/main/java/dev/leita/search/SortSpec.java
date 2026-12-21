package dev.leita.search;

public record SortSpec(String field, boolean ascending) {

  public static final String SCORE = "_score";
  public static final String ID = "_id";

  public static SortSpec byScore() {
    return new SortSpec(SCORE, false);
  }

  public boolean isScore() {
    return SCORE.equals(field);
  }
}
