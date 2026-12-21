package dev.leita.search.exec;

public final class EditDistance {

  private EditDistance() {}

  /** Insertions, deletions, substitutions and swaps of adjacent characters each cost one. */
  public static int damerauLevenshtein(final String a, final String b) {
    final int[][] d = new int[a.length() + 1][b.length() + 1];
    for (int i = 0; i <= a.length(); i++) {
      d[i][0] = i;
    }
    for (int j = 0; j <= b.length(); j++) {
      d[0][j] = j;
    }
    for (int i = 1; i <= a.length(); i++) {
      for (int j = 1; j <= b.length(); j++) {
        final int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
        int best = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
        if (i > 1
            && j > 1
            && a.charAt(i - 1) == b.charAt(j - 2)
            && a.charAt(i - 2) == b.charAt(j - 1)) {
          best = Math.min(best, d[i - 2][j - 2] + 1);
        }
        d[i][j] = best;
      }
    }
    return d[a.length()][b.length()];
  }

  public static boolean within(final String a, final String b, final int maxEdits) {
    if (Math.abs(a.length() - b.length()) > maxEdits) {
      return false;
    }
    return damerauLevenshtein(a, b) <= maxEdits;
  }
}
