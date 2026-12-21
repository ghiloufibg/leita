package dev.leita.index;

import dev.leita.codec.PostingsEnum;
import dev.leita.codec.SortedSetDocValues;
import dev.leita.codec.TermsEnum;

public final class SegmentReaders {

  private SegmentReaders() {}

  public static String id(final SegmentReader reader, final int doc) {
    final SortedSetDocValues ids = reader.field(SegmentReader.ID_FIELD).sortedValues();
    return ids.lookupOrd(ids.ord(doc, 0));
  }

  /** The doc id holding the external id, live or not, or -1 when the segment never saw it. */
  public static int lookupId(final SegmentReader reader, final String id) {
    final FieldReader ids = reader.field(SegmentReader.ID_FIELD);
    if (ids == null) {
      return -1;
    }
    final TermsEnum terms = ids.terms().iterator();
    if (!terms.seekExact(id)) {
      return -1;
    }
    final PostingsEnum postings = terms.postings(false);
    return postings.nextDoc();
  }

  /** The live doc id holding the external id, or -1. */
  public static int lookupLiveId(final SegmentReader reader, final String id) {
    final int doc = lookupId(reader, id);
    return doc >= 0 && reader.liveDocs().isLive(doc) ? doc : -1;
  }
}
