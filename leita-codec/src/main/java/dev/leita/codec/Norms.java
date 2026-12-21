package dev.leita.codec;

/** Number of indexed tokens of a text field per document, zero when the field is absent. */
public interface Norms {

  int length(int doc);
}
