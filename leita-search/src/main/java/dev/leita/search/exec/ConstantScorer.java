package dev.leita.search.exec;

final class ConstantScorer extends Scorer {

  private final Scorer inner;
  private final double score;

  ConstantScorer(final Scorer inner, final double score) {
    this.inner = inner;
    this.score = score;
  }

  @Override
  public int docId() {
    return inner.docId();
  }

  @Override
  public int nextDoc() {
    return inner.nextDoc();
  }

  @Override
  public int advance(final int target) {
    return inner.advance(target);
  }

  @Override
  public double score() {
    return score;
  }

  @Override
  public long cost() {
    return inner.cost();
  }
}
