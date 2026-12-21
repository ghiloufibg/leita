package dev.leita.search.exec;

import dev.leita.codec.Norms;
import dev.leita.codec.PostingsEnum;

final class TermScorer extends Scorer {

  private final PostingsEnum postings;
  private final Norms norms;
  private final double idf;
  private final double avgLength;

  TermScorer(
      final PostingsEnum postings, final Norms norms, final double idf, final double avgLength) {
    this.postings = postings;
    this.norms = norms;
    this.idf = idf;
    this.avgLength = avgLength;
  }

  @Override
  public int docId() {
    return postings.docId();
  }

  @Override
  public int nextDoc() {
    return postings.nextDoc();
  }

  @Override
  public int advance(final int target) {
    return postings.docId() >= target ? postings.docId() : postings.advance(target);
  }

  @Override
  public double score() {
    final int length = norms == null ? 0 : norms.length(postings.docId());
    return Bm25.score(idf, postings.freq(), length, avgLength, norms != null);
  }

  @Override
  public long cost() {
    return postings.cost();
  }
}
