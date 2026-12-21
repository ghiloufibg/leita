package dev.leita.search.exec;

import dev.leita.codec.PostingsEnum;

/** Document-at-a-time iterator over the matches of one query in one segment. */
public abstract class Scorer {

  public static final int NO_MORE_DOCS = PostingsEnum.NO_MORE_DOCS;

  public abstract int docId();

  public abstract int nextDoc();

  /** Moves to the first match at or after the target; returns the current doc if already there. */
  public abstract int advance(int target);

  public abstract double score();

  public abstract long cost();
}
