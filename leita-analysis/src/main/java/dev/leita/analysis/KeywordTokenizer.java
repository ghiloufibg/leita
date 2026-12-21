package dev.leita.analysis;

import java.util.List;

public final class KeywordTokenizer implements Tokenizer {

  @Override
  public List<Token> tokenize(final String text) {
    if (text.isEmpty()) {
      return List.of();
    }
    return List.of(new Token(text, 0, 0, text.length()));
  }
}
