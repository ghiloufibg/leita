package dev.leita.analysis;

public record Token(String term, int position, int startOffset, int endOffset) {

  public Token withTerm(final String newTerm) {
    return new Token(newTerm, position, startOffset, endOffset);
  }
}
