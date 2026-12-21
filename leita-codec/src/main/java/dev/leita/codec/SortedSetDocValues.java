package dev.leita.codec;

/** Per-document sorted ordinals into the term dictionary of the same field. */
public interface SortedSetDocValues {

  int count(int doc);

  long ord(int doc, int index);

  String lookupOrd(long ord);

  long valueCount();
}
