package dev.leita.index;

import dev.leita.core.Mapping;
import java.util.List;

/** What a restart needs to reopen the index: segments, mapping and where the translog resumes. */
public record CommitPoint(
    long generation,
    long translogGeneration,
    long nextSegmentNumber,
    Mapping mapping,
    List<SegmentCommit> segments) {

  public CommitPoint {
    segments = List.copyOf(segments);
  }

  /** A segment and the generation of its live-docs file, 0 when it has no deletions on disk. */
  public record SegmentCommit(String name, long deletionGeneration, int maxDoc) {}
}
