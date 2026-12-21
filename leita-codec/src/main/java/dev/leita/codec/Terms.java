package dev.leita.codec;

public interface Terms {

  long size();

  TermsEnum iterator();

  /** The term with the given ordinal, i.e. its position in sorted order. */
  String termAt(long ord);
}
