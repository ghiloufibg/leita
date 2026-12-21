package dev.leita.search;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.core.Mapping;
import dev.leita.index.DiskSegment;
import dev.leita.index.DocumentParser;
import dev.leita.index.MemoryIndex;
import dev.leita.index.MutableLiveDocs;
import dev.leita.index.SegmentInfo;
import dev.leita.index.SegmentReader;
import dev.leita.index.SegmentReaders;
import dev.leita.index.SegmentWriter;
import dev.leita.search.exec.IndexSearcher;
import dev.leita.search.reference.BruteForceSearcher;
import dev.leita.search.reference.DifferentialHarness;
import dev.leita.search.reference.RandomCorpus;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiskDifferentialTest {

  @TempDir Path dir;

  private record Corpus(
      Mapping mapping, List<BruteForceSearcher.Doc> docs, List<MemoryIndex> buffers) {}

  private static Corpus buildBuffers(final long seed, final int docCount, final int buffers) {
    final Random random = new Random(seed);
    final List<BruteForceSearcher.Doc> docs = RandomCorpus.docs(random, docCount);
    final List<MemoryIndex> indexes = new ArrayList<>();
    for (int i = 0; i < buffers; i++) {
      indexes.add(new MemoryIndex());
    }
    Mapping mapping = RandomCorpus.baseMapping();
    for (int i = 0; i < docs.size(); i++) {
      final DocumentParser.Result parsed =
          DocumentParser.parse(docs.get(i).id(), docs.get(i).source(), mapping);
      mapping = parsed.mapping();
      indexes.get(i % buffers).addDocument(parsed.document());
    }
    return new Corpus(mapping, docs, indexes);
  }

  private List<DiskSegment> flush(final List<MemoryIndex> buffers, final String prefix) {
    final List<DiskSegment> segments = new ArrayList<>();
    for (int i = 0; i < buffers.size(); i++) {
      final String name = prefix + i;
      SegmentWriter.write(dir, name, List.of(buffers.get(i).reader(name)), false);
      segments.add(DiskSegment.open(dir, name, true));
    }
    return segments;
  }

  private static void close(final List<DiskSegment> segments) {
    segments.forEach(DiskSegment::decRef);
  }

  @Test
  void a_flushed_segment_answers_like_the_oracle() {
    final Corpus corpus = buildBuffers(31, 300, 1);
    final List<DiskSegment> segments = flush(corpus.buffers(), "flush");
    try {
      final List<SegmentReader> readers = new ArrayList<>();
      for (final DiskSegment segment : segments) {
        readers.add(segment.reader(dev.leita.index.LiveDocs.all(segment.maxDoc())));
      }
      final IndexSearcher searcher = new IndexSearcher(readers, corpus.mapping());
      DifferentialHarness.run(corpus.mapping(), corpus.docs(), searcher::search, 31, 400);
    } finally {
      close(segments);
    }
  }

  private record Deleted(List<SegmentReader> readers, List<BruteForceSearcher.Doc> live) {}

  private static Deleted deleteSome(final List<DiskSegment> segments, final Corpus corpus) {
    final List<MutableLiveDocs> liveDocs = new ArrayList<>();
    for (final DiskSegment segment : segments) {
      liveDocs.add(new MutableLiveDocs(segment.maxDoc()));
    }
    final List<BruteForceSearcher.Doc> live = new ArrayList<>();
    final Set<String> deleted = new HashSet<>();
    for (int i = 0; i < corpus.docs().size(); i++) {
      final BruteForceSearcher.Doc doc = corpus.docs().get(i);
      if (i % 4 == 1) {
        for (int s = 0; s < segments.size(); s++) {
          final var reader = segments.get(s).reader(liveDocs.get(s));
          final int id = SegmentReaders.lookupId(reader, doc.id());
          if (id >= 0) {
            liveDocs.get(s).delete(id);
          }
        }
        deleted.add(doc.id());
      } else {
        live.add(doc);
      }
    }
    assertThat(deleted).isNotEmpty();
    final List<SegmentReader> readers = new ArrayList<>();
    for (int s = 0; s < segments.size(); s++) {
      readers.add(segments.get(s).reader(liveDocs.get(s).snapshot()));
    }
    return new Deleted(readers, live);
  }

  @Test
  void deletions_on_mapped_segments_are_invisible_to_search_and_statistics() {
    final Corpus corpus = buildBuffers(32, 320, 4);
    final List<DiskSegment> segments = flush(corpus.buffers(), "del");
    try {
      final Deleted deleted = deleteSome(segments, corpus);
      final IndexSearcher searcher = new IndexSearcher(deleted.readers(), corpus.mapping());
      DifferentialHarness.run(corpus.mapping(), deleted.live(), searcher::search, 32, 400);
    } finally {
      close(segments);
    }
  }

  @Test
  void merging_segments_drops_deleted_documents_and_keeps_results_identical() {
    final Corpus corpus = buildBuffers(33, 400, 5);
    final List<DiskSegment> segments = flush(corpus.buffers(), "m");
    try {
      final Deleted deleted = deleteSome(segments, corpus);
      final SegmentInfo merged = SegmentWriter.write(dir, "merged", deleted.readers(), false);
      assertThat(merged.maxDoc()).isEqualTo(deleted.live().size());
      final DiskSegment mergedSegment = DiskSegment.open(dir, "merged", true);
      try {
        final SegmentReader reader =
            mergedSegment.reader(dev.leita.index.LiveDocs.all(mergedSegment.maxDoc()));
        final IndexSearcher searcher = new IndexSearcher(List.of(reader), corpus.mapping());
        DifferentialHarness.run(corpus.mapping(), deleted.live(), searcher::search, 33, 400);
      } finally {
        mergedSegment.decRef();
      }
    } finally {
      close(segments);
    }
  }

  @Test
  void a_segment_with_no_live_document_is_not_written() {
    final Corpus corpus = buildBuffers(34, 10, 1);
    final MemoryIndex buffer = corpus.buffers().get(0);
    for (final BruteForceSearcher.Doc doc : corpus.docs()) {
      buffer.delete(doc.id());
    }
    assertThat(SegmentWriter.write(dir, "empty", List.of(buffer.reader("empty")), false)).isNull();
    assertThat(dir.resolve("empty.tim")).doesNotExist();
  }
}
