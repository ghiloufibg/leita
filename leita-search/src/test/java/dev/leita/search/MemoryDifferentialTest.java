package dev.leita.search;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.core.Mapping;
import dev.leita.index.DocumentParser;
import dev.leita.index.MemoryIndex;
import dev.leita.index.SegmentReader;
import dev.leita.search.exec.IndexSearcher;
import dev.leita.search.reference.BruteForceSearcher;
import dev.leita.search.reference.DifferentialHarness;
import dev.leita.search.reference.RandomCorpus;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class MemoryDifferentialTest {

  private record Built(
      Mapping mapping, List<SegmentReader> readers, List<BruteForceSearcher.Doc> live) {}

  private static Built build(
      final long seed, final int docCount, final int segments, final int deleteEvery) {
    final Random random = new Random(seed);
    final List<BruteForceSearcher.Doc> docs = RandomCorpus.docs(random, docCount);
    final List<MemoryIndex> indexes = new ArrayList<>();
    for (int i = 0; i < segments; i++) {
      indexes.add(new MemoryIndex());
    }
    Mapping mapping = RandomCorpus.baseMapping();
    final List<BruteForceSearcher.Doc> live = new ArrayList<>();
    for (int i = 0; i < docs.size(); i++) {
      final BruteForceSearcher.Doc doc = docs.get(i);
      final DocumentParser.Result parsed = DocumentParser.parse(doc.id(), doc.source(), mapping);
      mapping = parsed.mapping();
      final MemoryIndex index = indexes.get(i % segments);
      index.addDocument(parsed.document());
      if (deleteEvery > 0 && i % deleteEvery == 0) {
        index.delete(doc.id());
      } else {
        live.add(doc);
      }
    }
    final List<SegmentReader> readers = new ArrayList<>();
    for (int i = 0; i < indexes.size(); i++) {
      readers.add(indexes.get(i).reader("seg" + i));
    }
    return new Built(mapping, readers, live);
  }

  @Test
  void random_requests_match_the_oracle_on_a_single_segment() {
    for (final long seed : new long[] {1, 2, 3}) {
      final Built built = build(seed, 250, 1, 0);
      final IndexSearcher searcher = new IndexSearcher(built.readers(), built.mapping());
      final DifferentialHarness.Summary summary =
          DifferentialHarness.run(built.mapping(), built.live(), searcher::search, seed, 400);
      assertThat(summary.withAggregations()).isGreaterThan(50);
      assertThat(summary.withFieldSort()).isGreaterThan(100);
      System.out.println("single segment seed " + seed + ": " + summary);
    }
  }

  @Test
  void random_requests_match_the_oracle_on_many_segments_with_deleted_documents() {
    for (final long seed : new long[] {11, 12, 13}) {
      final Built built = build(seed, 300, 4, 5);
      final IndexSearcher searcher = new IndexSearcher(built.readers(), built.mapping());
      DifferentialHarness.run(built.mapping(), built.live(), searcher::search, seed, 400);
    }
  }

  @Test
  void parallel_segment_search_returns_the_same_results() {
    final ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      final Built built = build(21, 300, 5, 7);
      final IndexSearcher searcher = new IndexSearcher(built.readers(), built.mapping(), pool);
      DifferentialHarness.run(built.mapping(), built.live(), searcher::search, 21, 300);
    } finally {
      pool.shutdownNow();
    }
  }
}
