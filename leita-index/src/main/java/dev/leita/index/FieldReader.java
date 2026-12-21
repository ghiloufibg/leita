package dev.leita.index;

import dev.leita.codec.Norms;
import dev.leita.codec.NumericDocValues;
import dev.leita.codec.SortedSetDocValues;
import dev.leita.codec.Terms;
import dev.leita.core.FieldMapping;

/** Read access to one field of one segment. Members that do not apply to the type are null. */
public interface FieldReader {

  FieldMapping mapping();

  Terms terms();

  Norms norms();

  NumericDocValues numericValues();

  SortedSetDocValues sortedValues();

  /** Documents holding at least one value, deleted ones included. */
  int docCount();

  /** Sum of the token counts of a text field over all documents, deleted ones included. */
  long sumLength();
}
