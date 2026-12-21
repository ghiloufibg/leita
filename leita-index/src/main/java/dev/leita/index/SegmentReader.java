package dev.leita.index;

import java.util.Map;
import java.util.Set;

public interface SegmentReader {

  String ID_FIELD = "_id";

  String name();

  int maxDoc();

  LiveDocs liveDocs();

  /** Null when the segment has no document with the field. */
  FieldReader field(String name);

  Set<String> fieldNames();

  Map<String, Object> source(int doc);

  default int numDocs() {
    return liveDocs().liveCount();
  }
}
