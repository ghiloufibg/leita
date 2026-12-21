package dev.leita.analysis;

import java.util.List;
import java.util.Set;

public final class StopFilter implements TokenFilter {

  public static final Set<String> ENGLISH =
      Set.of(
          "a", "an", "and", "are", "as", "at", "be", "but", "by", "for", "if", "in", "into", "is",
          "it", "no", "not", "of", "on", "or", "such", "that", "the", "their", "then", "there",
          "these", "they", "this", "to", "was", "will", "with");

  private final Set<String> stopWords;

  public StopFilter(final Set<String> stopWords) {
    this.stopWords = Set.copyOf(stopWords);
  }

  @Override
  public List<Token> apply(final List<Token> tokens) {
    return tokens.stream().filter(t -> !stopWords.contains(t.term())).toList();
  }
}
