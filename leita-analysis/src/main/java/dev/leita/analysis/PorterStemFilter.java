package dev.leita.analysis;

import java.util.List;

public final class PorterStemFilter implements TokenFilter {

  @Override
  public List<Token> apply(final List<Token> tokens) {
    return tokens.stream().map(t -> t.withTerm(PorterStemmer.stem(t.term()))).toList();
  }
}
