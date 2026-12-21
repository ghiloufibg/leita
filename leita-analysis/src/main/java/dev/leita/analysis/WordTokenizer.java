package dev.leita.analysis;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class WordTokenizer implements Tokenizer {

  private static final ThreadLocal<BreakIterator> BREAKS =
      ThreadLocal.withInitial(() -> BreakIterator.getWordInstance(Locale.ROOT));

  @Override
  public List<Token> tokenize(final String text) {
    final List<Token> tokens = new ArrayList<>();
    final BreakIterator breaks = BREAKS.get();
    breaks.setText(text);
    int position = 0;
    int start = breaks.first();
    for (int end = breaks.next(); end != BreakIterator.DONE; start = end, end = breaks.next()) {
      final String word = text.substring(start, end);
      if (containsLetterOrDigit(word)) {
        tokens.add(new Token(word, position++, start, end));
      }
    }
    return tokens;
  }

  private static boolean containsLetterOrDigit(final String word) {
    return word.codePoints().anyMatch(Character::isLetterOrDigit);
  }
}
