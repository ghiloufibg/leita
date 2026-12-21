package dev.leita.codec;

/** Per-document sorted numeric values. Doubles are stored in a sortable long encoding. */
public interface NumericDocValues {

  int count(int doc);

  long value(int doc, int index);
}
