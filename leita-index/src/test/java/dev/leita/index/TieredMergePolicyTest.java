package dev.leita.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.index.TieredMergePolicy.Candidate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TieredMergePolicyTest {

  private static Candidate segment(final String name, final int live) {
    return new Candidate(name, live, live);
  }

  @Test
  void nothing_is_merged_below_the_merge_factor() {
    assertThat(TieredMergePolicy.select(List.of(segment("a", 10), segment("b", 10)), 4, 1_000_000))
        .isEmpty();
  }

  @Test
  void tiny_segments_merge_together_once_there_are_enough() {
    final List<Candidate> segments = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      segments.add(segment("s" + i, 10 + i));
    }
    assertThat(TieredMergePolicy.select(segments, 4, 1_000_000))
        .containsExactly("s0", "s1", "s2", "s3");
  }

  @Test
  void segments_of_very_different_sizes_are_not_merged_together() {
    final List<Candidate> segments =
        List.of(segment("big", 1_000_000), segment("a", 10), segment("b", 10), segment("c", 10));
    assertThat(TieredMergePolicy.select(segments, 4, 10_000_000)).isEmpty();
  }

  @Test
  void a_group_that_would_exceed_the_maximum_merged_size_is_skipped() {
    final List<Candidate> segments = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      segments.add(segment("s" + i, 900));
    }
    assertThat(TieredMergePolicy.select(segments, 4, 3000)).isEmpty();
    assertThat(TieredMergePolicy.select(segments, 4, 4000)).hasSize(4);
  }

  @Test
  void a_segment_that_is_mostly_deletions_is_rewritten_alone() {
    final List<Candidate> segments =
        List.of(new Candidate("dirty", 40, 100), segment("clean", 5000));
    assertThat(TieredMergePolicy.select(segments, 4, 1_000_000)).containsExactly("dirty");
  }
}
