package dev.leita.search.exec;

import java.util.Arrays;
import java.util.Comparator;

/**
 * Conjunction of the required clauses, disjunction of the optional ones, minus the excluded ones.
 * The score is the sum of the must scores then the matching should scores, in clause order.
 */
final class BoolScorer extends Scorer {

  private final Scorer[] must;
  private final Scorer[] required;
  private final Scorer[] should;
  private final Disjunction shouldQueue;
  private final Scorer[] mustNot;
  private final int minShould;
  private int doc = -1;

  /** The filter clauses are required but do not contribute to the score. */
  BoolScorer(
      final Scorer[] must,
      final Scorer[] filter,
      final Scorer[] should,
      final Scorer[] mustNot,
      final int minShould) {
    this.must = must;
    final Scorer[] all = new Scorer[must.length + filter.length];
    System.arraycopy(must, 0, all, 0, must.length);
    System.arraycopy(filter, 0, all, must.length, filter.length);
    Arrays.sort(all, Comparator.comparingLong(Scorer::cost));
    this.required = all;
    this.should = should;
    this.shouldQueue = should.length == 0 ? null : new Disjunction(should);
    this.mustNot = mustNot;
    this.minShould = minShould;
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
    int from = target;
    while (true) {
      final int candidate = nextCandidate(from);
      if (candidate == NO_MORE_DOCS) {
        return doc = NO_MORE_DOCS;
      }
      if (!excluded(candidate) && enoughShould(candidate)) {
        return doc = candidate;
      }
      from = candidate + 1;
    }
  }

  private int nextCandidate(final int target) {
    if (required.length > 0) {
      return advanceRequired(target);
    }
    return shouldQueue == null ? NO_MORE_DOCS : shouldQueue.advance(target);
  }

  private int advanceRequired(final int target) {
    final Scorer lead = required[0];
    int candidate = lead.advance(target);
    outer:
    while (candidate != NO_MORE_DOCS) {
      for (int i = 1; i < required.length; i++) {
        final int d = required[i].advance(candidate);
        if (d != candidate) {
          if (d == NO_MORE_DOCS) {
            return NO_MORE_DOCS;
          }
          candidate = lead.advance(d);
          continue outer;
        }
      }
      return candidate;
    }
    return NO_MORE_DOCS;
  }

  private boolean excluded(final int candidate) {
    for (final Scorer scorer : mustNot) {
      if (scorer.advance(candidate) == candidate) {
        return true;
      }
    }
    return false;
  }

  private boolean enoughShould(final int candidate) {
    if (shouldQueue == null) {
      return true;
    }
    if (required.length > 0) {
      shouldQueue.advance(candidate);
    }
    if (minShould <= 0) {
      return true;
    }
    int matching = 0;
    for (final Scorer scorer : should) {
      if (scorer.docId() == candidate) {
        matching++;
      }
    }
    return matching >= minShould;
  }

  @Override
  public double score() {
    double total = 0;
    for (final Scorer scorer : must) {
      total += scorer.score();
    }
    for (final Scorer scorer : should) {
      if (scorer.docId() == doc) {
        total += scorer.score();
      }
    }
    return total;
  }

  @Override
  public long cost() {
    if (required.length > 0) {
      return required[0].cost();
    }
    return shouldQueue == null ? 0 : shouldQueue.cost();
  }
}
