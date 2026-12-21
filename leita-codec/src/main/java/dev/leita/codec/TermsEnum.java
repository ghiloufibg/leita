package dev.leita.codec;

/** Walks the sorted terms of one field; the order is {@code TermOrder}. */
public interface TermsEnum {

  enum SeekStatus {
    FOUND,
    NOT_FOUND,
    END
  }

  /** Positions on the given term, or on the next greater one when it is absent. */
  SeekStatus seekCeil(String term);

  /** Moves to the next term; from the unpositioned state it moves to the first term. */
  boolean next();

  String term();

  int docFreq();

  long totalTermFreq();

  PostingsEnum postings(boolean withPositions);

  default boolean seekExact(final String term) {
    return seekCeil(term) == SeekStatus.FOUND;
  }
}
