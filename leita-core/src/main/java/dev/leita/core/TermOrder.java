package dev.leita.core;

import java.util.Comparator;

/** Terms are ordered by Unicode code point, which equals the order of their UTF-8 bytes. */
public final class TermOrder {

  public static final Comparator<String> COMPARATOR = TermOrder::compare;

  private TermOrder() {}

  public static int compare(final String a, final String b) {
    final int length = Math.min(a.length(), b.length());
    for (int i = 0; i < length; i++) {
      final char ca = a.charAt(i);
      final char cb = b.charAt(i);
      if (ca != cb) {
        return fixSurrogate(ca) - fixSurrogate(cb);
      }
    }
    return a.length() - b.length();
  }

  // Moves surrogates above the rest of the BMP so UTF-16 order matches code point order.
  private static int fixSurrogate(final char c) {
    if (c >= 0xd800 && c <= 0xdfff) {
      return c + 0x2000;
    }
    if (c >= 0xe000) {
      return c - 0x800;
    }
    return c;
  }
}
