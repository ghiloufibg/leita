package dev.leita.search.exec;

import java.util.function.IntPredicate;

/** Scans every document of a segment and matches those accepted by the predicate. */
final class PredicateScorer extends Scorer {

  private final int maxDoc;
  private final IntPredicate predicate;
  private final double score;
  private int doc = -1;

  PredicateScorer(final int maxDoc, final IntPredicate predicate, final double score) {
    this.maxDoc = maxDoc;
    this.predicate = predicate;
    this.score = score;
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
    for (int candidate = target; candidate < maxDoc; candidate++) {
      if (predicate.test(candidate)) {
        return doc = candidate;
      }
    }
    return doc = NO_MORE_DOCS;
  }

  @Override
  public double score() {
    return score;
  }

  @Override
  public long cost() {
    return maxDoc;
  }
}
