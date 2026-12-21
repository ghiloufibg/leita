package dev.leita.index;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Picks segments to merge. Segments are bucketed by size: once {@code mergeFactor} segments of
 * similar size exist they are merged into one of the next tier, so each document is rewritten only
 * about log(n) times. A segment that is mostly deletions is rewritten on its own to reclaim space.
 */
public final class TieredMergePolicy {

  /** Segments smaller than this count as the same size, so tiny flushes merge together. */
  public static final int FLOOR_DOCS = 1000;

  private static final double RECLAIM_DELETE_RATIO = 0.5;

  public record Candidate(String name, int liveDocs, int maxDoc) {}

  private TieredMergePolicy() {}

  /** The names to merge together, or an empty list when nothing is worth merging. */
  public static List<String> select(
      final List<Candidate> candidates, final int mergeFactor, final int maxMergedDocs) {
    for (final Candidate candidate : candidates) {
      final int deleted = candidate.maxDoc() - candidate.liveDocs();
      if (candidate.maxDoc() > 0 && deleted >= RECLAIM_DELETE_RATIO * candidate.maxDoc()) {
        return List.of(candidate.name());
      }
    }
    final List<Candidate> bySize = new ArrayList<>(candidates);
    bySize.sort(Comparator.comparingInt(Candidate::liveDocs).thenComparing(Candidate::name));
    for (int start = 0; start + mergeFactor <= bySize.size(); start++) {
      final long smallest = Math.max(bySize.get(start).liveDocs(), FLOOR_DOCS);
      final List<String> group = new ArrayList<>();
      long total = 0;
      for (int i = start; i < bySize.size() && group.size() < mergeFactor; i++) {
        final Candidate candidate = bySize.get(i);
        if (Math.max(candidate.liveDocs(), FLOOR_DOCS) > smallest * mergeFactor) {
          break;
        }
        total += candidate.liveDocs();
        group.add(candidate.name());
      }
      if (group.size() == mergeFactor && total <= maxMergedDocs) {
        return group;
      }
    }
    return List.of();
  }
}
