package dev.leita.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PostingsCodecTest {

  @TempDir Path dir;

  private record Term(int[] docs, int[] freqs, int[][] positions) {}

  private static Term randomTerm(
      final Random random, final int docCount, final int maxGap, final int maxFreq) {
    final int[] docs = new int[docCount];
    final int[] freqs = new int[docCount];
    final int[][] positions = new int[docCount][];
    int doc = -1;
    for (int i = 0; i < docCount; i++) {
      doc += 1 + (maxGap == 0 ? 0 : random.nextInt(maxGap));
      docs[i] = doc;
      freqs[i] = 1 + random.nextInt(maxFreq);
      positions[i] = new int[freqs[i]];
      int position = random.nextInt(5);
      for (int p = 0; p < freqs[i]; p++) {
        positions[i][p] = position;
        position += 1 + random.nextInt(20);
      }
    }
    return new Term(docs, freqs, positions);
  }

  private record Written(Path docs, Path positions, List<TermMeta> metas) {}

  private Written write(final List<Term> terms, final boolean withPositions) {
    final Path docFile = dir.resolve("t" + System.nanoTime() + ".doc");
    final Path posFile = dir.resolve("t" + System.nanoTime() + ".pos");
    final List<TermMeta> metas = new ArrayList<>();
    try (IndexOutput docOut = new IndexOutput(docFile);
        IndexOutput posOut = new IndexOutput(posFile)) {
      CodecUtil.writeHeader(docOut, "docs", 1);
      CodecUtil.writeHeader(posOut, "pos", 1);
      final PostingsWriter writer = new PostingsWriter(docOut, withPositions ? posOut : null);
      for (final Term term : terms) {
        writer.startTerm();
        for (int i = 0; i < term.docs.length; i++) {
          writer.addDoc(term.docs[i], term.freqs[i]);
          if (withPositions) {
            for (final int position : term.positions[i]) {
              writer.addPosition(position);
            }
          }
        }
        metas.add(writer.finishTerm());
      }
      CodecUtil.writeFooter(docOut);
      CodecUtil.writeFooter(posOut);
    }
    return new Written(docFile, posFile, metas);
  }

  private static void assertLinearScan(
      final PostingsEnum postings, final Term term, final boolean positions) {
    assertThat(postings.docId()).isEqualTo(-1);
    for (int i = 0; i < term.docs.length; i++) {
      assertThat(postings.nextDoc()).isEqualTo(term.docs[i]);
      assertThat(postings.freq()).isEqualTo(term.freqs[i]);
      if (positions && i % 3 == 0) {
        for (final int expected : term.positions[i]) {
          assertThat(postings.nextPosition()).isEqualTo(expected);
        }
      }
    }
    assertThat(postings.nextDoc()).isEqualTo(PostingsEnum.NO_MORE_DOCS);
    assertThat(postings.nextDoc()).isEqualTo(PostingsEnum.NO_MORE_DOCS);
  }

  private static int expectedAdvance(final Term term, final int target) {
    for (final int doc : term.docs) {
      if (doc >= target) {
        return doc;
      }
    }
    return PostingsEnum.NO_MORE_DOCS;
  }

  @Test
  void round_trips_terms_around_the_block_boundaries() {
    final Random random = new Random(1);
    final int[] sizes = {1, 2, 5, 127, 128, 129, 255, 256, 257, 384, 1000, 5000};
    final List<Term> terms = new ArrayList<>();
    for (final int size : sizes) {
      terms.add(randomTerm(random, size, 40, 4));
    }
    final Written written = write(terms, true);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment docs = MappedFile.map(written.docs(), arena);
      final MemorySegment positions = MappedFile.map(written.positions(), arena);
      for (int t = 0; t < terms.size(); t++) {
        final TermMeta meta = written.metas().get(t);
        assertThat(meta.docFreq()).isEqualTo(sizes[t]);
        final PostingsReader reader =
            new PostingsReader(docs, meta.docFp(), meta.docFreq(), positions, meta.posFp());
        assertLinearScan(reader, terms.get(t), true);
      }
    }
  }

  @Test
  void advance_matches_a_linear_scan_for_random_targets() {
    final Random random = new Random(2);
    final List<Term> terms = new ArrayList<>();
    for (final int size : new int[] {3, 128, 129, 700, 20_000}) {
      terms.add(randomTerm(random, size, 30, 3));
    }
    final Written written = write(terms, true);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment docs = MappedFile.map(written.docs(), arena);
      final MemorySegment positions = MappedFile.map(written.positions(), arena);
      for (int t = 0; t < terms.size(); t++) {
        final Term term = terms.get(t);
        final TermMeta meta = written.metas().get(t);
        final int lastDoc = term.docs[term.docs.length - 1];
        for (int round = 0; round < 40; round++) {
          final PostingsReader reader =
              new PostingsReader(docs, meta.docFp(), meta.docFreq(), positions, meta.posFp());
          int target = -1;
          while (true) {
            target += 1 + random.nextInt(Math.max(1, lastDoc / 6));
            final int expected = expectedAdvance(term, target);
            assertThat(reader.advance(target))
                .as("advance(%d) term %d", target, t)
                .isEqualTo(expected);
            if (expected == PostingsEnum.NO_MORE_DOCS) {
              break;
            }
            final int index = java.util.Arrays.binarySearch(term.docs, expected);
            assertThat(reader.freq()).isEqualTo(term.freqs[index]);
            for (final int position : term.positions[index]) {
              assertThat(reader.nextPosition()).isEqualTo(position);
            }
            target = expected;
          }
        }
      }
    }
  }

  @Test
  void a_term_present_in_every_document_packs_to_zero_width_blocks() {
    final Term every = randomTerm(new Random(3), 1024, 0, 1);
    final Written written = write(List.of(every), false);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment docs = MappedFile.map(written.docs(), arena);
      final TermMeta meta = written.metas().get(0);
      assertThat(meta.posFp()).isEqualTo(-1);
      final PostingsReader reader =
          new PostingsReader(docs, meta.docFp(), meta.docFreq(), null, -1);
      assertLinearScan(reader, every, false);
      final long size = docs.byteSize();
      assertThat(size)
          .as("1024 consecutive docs with freq 1 are eight blocks of zero-width values")
          .isLessThan(120);
    }
  }

  @Test
  void a_single_document_term_works_with_and_without_positions() {
    final Term single = new Term(new int[] {41}, new int[] {3}, new int[][] {{2, 9, 30}});
    final Written written = write(List.of(single), true);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment docs = MappedFile.map(written.docs(), arena);
      final MemorySegment positions = MappedFile.map(written.positions(), arena);
      final TermMeta meta = written.metas().get(0);
      final PostingsReader reader =
          new PostingsReader(docs, meta.docFp(), 1, positions, meta.posFp());
      assertThat(reader.advance(0)).isEqualTo(41);
      assertThat(reader.freq()).isEqualTo(3);
      assertThat(reader.nextPosition()).isEqualTo(2);
      assertThat(reader.nextPosition()).isEqualTo(9);
      assertThat(reader.nextPosition()).isEqualTo(30);
      assertThatThrownBy(reader::nextPosition).isInstanceOf(IllegalStateException.class);
      assertThat(reader.advance(42)).isEqualTo(PostingsEnum.NO_MORE_DOCS);

      final PostingsReader noPositions = new PostingsReader(docs, meta.docFp(), 1, null, -1);
      assertThat(noPositions.nextDoc()).isEqualTo(41);
      assertThatThrownBy(noPositions::nextPosition).isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void total_term_frequency_and_doc_freq_are_reported() {
    final Term term = randomTerm(new Random(4), 300, 10, 5);
    final Written written = write(List.of(term), true);
    final TermMeta meta = written.metas().get(0);
    assertThat(meta.docFreq()).isEqualTo(300);
    assertThat(meta.totalTermFreq())
        .isEqualTo(java.util.Arrays.stream(term.freqs).asLongStream().sum());
  }

  @Test
  void the_writer_rejects_unordered_docs_and_empty_frequencies() {
    final Path docFile = dir.resolve("bad.doc");
    try (IndexOutput docOut = new IndexOutput(docFile)) {
      final PostingsWriter writer = new PostingsWriter(docOut, null);
      writer.startTerm();
      writer.addDoc(5, 1);
      assertThatThrownBy(() -> writer.addDoc(5, 1)).isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> writer.addDoc(9, 0)).isInstanceOf(IllegalArgumentException.class);
    }
  }
}
