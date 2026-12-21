package dev.leita.analysis;

import java.text.Normalizer;
import java.util.List;
import java.util.Map;

public final class AsciiFoldingFilter implements TokenFilter {

  private static final Map<Character, String> SPECIAL =
      Map.ofEntries(
          Map.entry('ß', "ss"),
          Map.entry('æ', "ae"),
          Map.entry('Æ', "AE"),
          Map.entry('œ', "oe"),
          Map.entry('Œ', "OE"),
          Map.entry('ø', "o"),
          Map.entry('Ø', "O"),
          Map.entry('ł', "l"),
          Map.entry('Ł', "L"),
          Map.entry('đ', "d"),
          Map.entry('Đ', "D"),
          Map.entry('þ', "th"),
          Map.entry('Þ', "TH"),
          Map.entry('ð', "d"),
          Map.entry('Ð', "D"),
          Map.entry('ı', "i"));

  @Override
  public List<Token> apply(final List<Token> tokens) {
    return tokens.stream().map(t -> t.withTerm(fold(t.term()))).toList();
  }

  static String fold(final String term) {
    if (isAscii(term)) {
      return term;
    }
    final String decomposed = Normalizer.normalize(term, Normalizer.Form.NFD);
    final StringBuilder out = new StringBuilder(decomposed.length());
    for (int i = 0; i < decomposed.length(); i++) {
      final char c = decomposed.charAt(i);
      if (Character.getType(c) == Character.NON_SPACING_MARK) {
        continue;
      }
      final String special = SPECIAL.get(c);
      if (special == null) {
        out.append(c);
      } else {
        out.append(special);
      }
    }
    return out.toString();
  }

  private static boolean isAscii(final String term) {
    for (int i = 0; i < term.length(); i++) {
      if (term.charAt(i) >= 0x80) {
        return false;
      }
    }
    return true;
  }
}
