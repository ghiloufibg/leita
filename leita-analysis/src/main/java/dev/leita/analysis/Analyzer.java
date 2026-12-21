package dev.leita.analysis;

import java.util.List;

public record Analyzer(String name, Tokenizer tokenizer, List<TokenFilter> filters) {

  public Analyzer {
    filters = List.copyOf(filters);
  }

  public List<Token> analyze(final String text) {
    List<Token> tokens = tokenizer.tokenize(text);
    for (final TokenFilter filter : filters) {
      tokens = filter.apply(tokens);
    }
    return tokens;
  }
}
