package dev.leita.search;

import java.util.List;

public record HighlightSpec(List<String> fields, String preTag, String postTag, int fragmentSize) {

  public static final int DEFAULT_FRAGMENT_SIZE = 150;

  public HighlightSpec {
    fields = List.copyOf(fields);
  }

  public static HighlightSpec of(final String... fields) {
    return new HighlightSpec(List.of(fields), "<em>", "</em>", DEFAULT_FRAGMENT_SIZE);
  }
}
