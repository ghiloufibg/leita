package dev.leita.search.exec;

import dev.leita.codec.Norms;
import dev.leita.codec.PostingsEnum;
import java.util.Arrays;

final class PhraseScorer extends Scorer {

  private final PostingsEnum[] enums;
  private final int[] offsets;
  private final int lead;
  private final Norms norms;
  private final double idf;
  private final double avgLength;
  private int doc = -1;
  private int phraseFreq;

  /** The offsets are the term positions in the query relative to the first term. */
  PhraseScorer(
      final PostingsEnum[] enums,
      final int[] offsets,
      final Norms norms,
      final double idf,
      final double avgLength) {
    this.enums = enums;
    this.offsets = offsets;
    this.norms = norms;
    this.idf = idf;
    this.avgLength = avgLength;
    int cheapest = 0;
    for (int i = 1; i < enums.length; i++) {
      if (enums[i].cost() < enums[cheapest].cost()) {
        cheapest = i;
      }
    }
    this.lead = cheapest;
  }

  @Override
  public int docId() {
    return doc;
  }

  @Override
  public int nextDoc() {
    return advance(doc + 1);
  }

  @Override
  public int advance(final int target) {
    if (doc >= target) {
      return doc;
    }
    int candidate = advanceEnum(enums[lead], target);
    while (candidate != NO_MORE_DOCS) {
      final int aligned = alignOthers(candidate);
      if (aligned == candidate) {
        phraseFreq = countPhrases();
        if (phraseFreq > 0) {
          return doc = candidate;
        }
        candidate = enums[lead].nextDoc();
      } else {
        candidate = aligned == NO_MORE_DOCS ? NO_MORE_DOCS : advanceEnum(enums[lead], aligned);
      }
    }
    return doc = NO_MORE_DOCS;
  }

  private static int advanceEnum(final PostingsEnum e, final int target) {
    return e.docId() >= target ? e.docId() : e.advance(target);
  }

  // Returns the candidate when every term is on it, otherwise the first doc some term jumped to.
  private int alignOthers(final int candidate) {
    for (final PostingsEnum e : enums) {
      final int d = advanceEnum(e, candidate);
      if (d != candidate) {
        return d;
      }
    }
    return candidate;
  }

  private int countPhrases() {
    final int[][] positions = new int[enums.length][];
    for (int i = 0; i < enums.length; i++) {
      positions[i] = new int[enums[i].freq()];
      for (int p = 0; p < positions[i].length; p++) {
        positions[i][p] = enums[i].nextPosition();
      }
    }
    int count = 0;
    for (final int start : positions[0]) {
      boolean all = true;
      for (int i = 1; i < positions.length && all; i++) {
        all = Arrays.binarySearch(positions[i], start + offsets[i]) >= 0;
      }
      if (all) {
        count++;
      }
    }
    return count;
  }

  @Override
  public double score() {
    return Bm25.score(idf, phraseFreq, norms.length(doc), avgLength, true);
  }

  @Override
  public long cost() {
    return enums[lead].cost();
  }
}
