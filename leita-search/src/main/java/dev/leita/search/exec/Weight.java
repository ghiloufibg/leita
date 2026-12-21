package dev.leita.search.exec;

import dev.leita.index.SegmentReader;

/** A query bound to the statistics of one searcher, able to score any of its segments. */
public interface Weight {

  /** The matches of this query in the segment, or null when there can be none. */
  Scorer scorer(SegmentReader reader);
}
