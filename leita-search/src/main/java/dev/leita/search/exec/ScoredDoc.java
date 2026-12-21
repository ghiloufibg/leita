package dev.leita.search.exec;

import dev.leita.index.SegmentReader;
import dev.leita.index.SegmentReaders;

/**
 * A collected hit; the external id is resolved lazily because most hits are never compared on it.
 */
final class ScoredDoc {

  final SegmentReader reader;
  final int doc;
  final double score;
  final Object[] keys;
  private String id;

  ScoredDoc(final SegmentReader reader, final int doc, final double score, final Object[] keys) {
    this.reader = reader;
    this.doc = doc;
    this.score = score;
    this.keys = keys;
  }

  String id() {
    if (id == null) {
      id = SegmentReaders.id(reader, doc);
    }
    return id;
  }
}
