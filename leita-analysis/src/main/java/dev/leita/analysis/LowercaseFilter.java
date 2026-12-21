package dev.leita.analysis;

import java.util.List;
import java.util.Locale;

public final class LowercaseFilter implements TokenFilter {

  @Override
  public List<Token> apply(final List<Token> tokens) {
    return tokens.stream().map(t -> t.withTerm(t.term().toLowerCase(Locale.ROOT))).toList();
  }
}
