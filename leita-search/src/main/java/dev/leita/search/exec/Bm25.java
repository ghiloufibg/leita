package dev.leita.search.exec;

public final class Bm25 {

  public static final double K1 = 1.2;
  public static final double B = 0.75;

  private Bm25() {}

  public static double idf(final long docCount, final long docFreq) {
    return Math.log(1 + (docCount - docFreq + 0.5) / (docFreq + 0.5));
  }

  /**
   * Lucene-style BM25 without the constant (k1 + 1) factor. The document length is compared to the
   * field average; fields without norms (keywords) skip the length normalization.
   */
  public static double score(
      final double idf,
      final double tf,
      final int length,
      final double avgLength,
      final boolean norms) {
    if (!norms) {
      return idf * tf / (tf + K1);
    }
    return idf * tf / (tf + K1 * (1 - B + B * length / avgLength));
  }
}
