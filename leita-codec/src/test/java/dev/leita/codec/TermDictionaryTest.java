package dev.leita.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.TermOrder;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TermDictionaryTest {

  @TempDir Path dir;

  private static String randomTerm(final Random random) {
    final StringBuilder term = new StringBuilder();
    final int length = random.nextInt(12);
    for (int i = 0; i < length; i++) {
      switch (random.nextInt(6)) {
        case 0 -> term.appendCodePoint(0x1F600 + random.nextInt(50));
        case 1 -> term.append((char) (0xE000 + random.nextInt(100)));
        case 2 -> term.append((char) (0xE9 + random.nextInt(10)));
        default -> term.append((char) ('a' + random.nextInt(4)));
      }
    }
    return term.toString();
  }

  private record Built(
      Path file, TermDictionaryWriter.FieldDictionary location, TreeMap<String, TermMeta> terms) {}

  private Built build(final TreeMap<String, TermMeta> terms) {
    final Path file = dir.resolve("dict" + System.nanoTime() + ".tim");
    final TermDictionaryWriter.FieldDictionary location;
    try (IndexOutput out = new IndexOutput(file)) {
      CodecUtil.writeHeader(out, "dict", 1);
      final TermDictionaryWriter writer = new TermDictionaryWriter(out);
      writer.startField();
      terms.forEach(writer::addTerm);
      location = writer.finishField();
      CodecUtil.writeFooter(out);
    }
    return new Built(file, location, terms);
  }

  private static TreeMap<String, TermMeta> randomTerms(final Random random, final int count) {
    final TreeMap<String, TermMeta> terms = new TreeMap<>(TermOrder.COMPARATOR);
    long docFp = 0;
    while (terms.size() < count) {
      docFp += 1 + random.nextInt(500);
      terms.putIfAbsent(
          randomTerm(random),
          new TermMeta(1 + random.nextInt(50), 60 + random.nextInt(100), docFp, docFp * 2));
    }
    final TreeMap<String, TermMeta> ordered = new TreeMap<>(TermOrder.COMPARATOR);
    long fp = 0;
    for (final String term : terms.keySet()) {
      final TermMeta meta = terms.get(term);
      fp += 1 + random.nextInt(500);
      ordered.put(term, new TermMeta(meta.docFreq(), meta.totalTermFreq(), fp, fp * 2));
    }
    return ordered;
  }

  @Test
  void iterates_every_term_in_code_point_order_with_its_metadata() {
    final Built built = build(randomTerms(new Random(1), 1000));
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(built.file(), arena);
      final TermDictionaryReader reader =
          new TermDictionaryReader(segment, built.location(), segment, null);
      assertThat(reader.size()).isEqualTo(built.terms().size());
      final TermsEnum terms = reader.iterator();
      final List<String> seen = new ArrayList<>();
      while (terms.next()) {
        seen.add(terms.term());
        final TermMeta meta = built.terms().get(terms.term());
        assertThat(terms.docFreq()).isEqualTo(meta.docFreq());
        assertThat(terms.totalTermFreq()).isEqualTo(meta.totalTermFreq());
      }
      assertThat(seen).isEqualTo(new ArrayList<>(built.terms().keySet()));
      assertThat(terms.next()).isFalse();
    }
  }

  @Test
  void seek_ceil_agrees_with_a_sorted_map() {
    final Random random = new Random(2);
    final Built built = build(randomTerms(random, 700));
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(built.file(), arena);
      final TermDictionaryReader reader =
          new TermDictionaryReader(segment, built.location(), segment, null);
      final TermsEnum terms = reader.iterator();
      for (int i = 0; i < 3000; i++) {
        final String probe =
            i % 2 == 0
                ? randomTerm(random)
                : new ArrayList<>(built.terms().keySet()).get(random.nextInt(700));
        final String expected = built.terms().ceilingKey(probe);
        final TermsEnum.SeekStatus status = terms.seekCeil(probe);
        if (expected == null) {
          assertThat(status).isEqualTo(TermsEnum.SeekStatus.END);
        } else {
          assertThat(terms.term()).as("ceiling of '%s'", probe).isEqualTo(expected);
          assertThat(status)
              .isEqualTo(
                  expected.equals(probe)
                      ? TermsEnum.SeekStatus.FOUND
                      : TermsEnum.SeekStatus.NOT_FOUND);
        }
      }
    }
  }

  @Test
  void seeking_then_iterating_continues_from_the_found_term() {
    final TreeMap<String, TermMeta> terms = randomTerms(new Random(3), 100);
    final Built built = build(terms);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(built.file(), arena);
      final TermsEnum enumeration =
          new TermDictionaryReader(segment, built.location(), segment, null).iterator();
      final String start = new ArrayList<>(terms.keySet()).get(37);
      assertThat(enumeration.seekExact(start)).isTrue();
      for (final String expected : terms.tailMap(start, false).keySet()) {
        assertThat(enumeration.next()).isTrue();
        assertThat(enumeration.term()).isEqualTo(expected);
      }
      assertThat(enumeration.next()).isFalse();
    }
  }

  @Test
  void term_at_returns_the_term_with_that_ordinal() {
    final TreeMap<String, TermMeta> terms = randomTerms(new Random(4), 333);
    final Built built = build(terms);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(built.file(), arena);
      final TermDictionaryReader reader =
          new TermDictionaryReader(segment, built.location(), segment, null);
      final List<String> sorted = new ArrayList<>(terms.keySet());
      for (int ord = 0; ord < sorted.size(); ord++) {
        assertThat(reader.termAt(ord)).isEqualTo(sorted.get(ord));
      }
      assertThatThrownBy(() -> reader.termAt(sorted.size()))
          .isInstanceOf(LeitaCorruptionException.class);
    }
  }

  @Test
  void empty_single_and_very_long_terms_work() {
    final TreeMap<String, TermMeta> terms = new TreeMap<>(TermOrder.COMPARATOR);
    terms.put("only", new TermMeta(1, 1, 5, -1));
    final Built single = build(terms);
    final TreeMap<String, TermMeta> empty = new TreeMap<>(TermOrder.COMPARATOR);
    final Built none = build(empty);
    final String huge = "x".repeat(50_000);
    final TreeMap<String, TermMeta> longTerms = new TreeMap<>(TermOrder.COMPARATOR);
    longTerms.put("a", new TermMeta(1, 1, 1, -1));
    longTerms.put(huge, new TermMeta(2, 2, 2, -1));
    longTerms.put(huge + "y", new TermMeta(3, 3, 3, -1));
    final Built longBuilt = build(longTerms);
    try (Arena arena = Arena.ofConfined()) {
      MemorySegment segment = MappedFile.map(single.file(), arena);
      TermsEnum terms1 =
          new TermDictionaryReader(segment, single.location(), segment, null).iterator();
      assertThat(terms1.seekCeil("only")).isEqualTo(TermsEnum.SeekStatus.FOUND);
      assertThat(terms1.seekCeil("zzz")).isEqualTo(TermsEnum.SeekStatus.END);
      assertThat(terms1.seekCeil("")).isEqualTo(TermsEnum.SeekStatus.NOT_FOUND);

      segment = MappedFile.map(none.file(), arena);
      final TermDictionaryReader emptyReader =
          new TermDictionaryReader(segment, none.location(), segment, null);
      assertThat(emptyReader.size()).isZero();
      assertThat(emptyReader.iterator().next()).isFalse();
      assertThat(emptyReader.iterator().seekCeil("a")).isEqualTo(TermsEnum.SeekStatus.END);

      segment = MappedFile.map(longBuilt.file(), arena);
      final TermsEnum longEnum =
          new TermDictionaryReader(segment, longBuilt.location(), segment, null).iterator();
      assertThat(longEnum.seekExact(huge)).isTrue();
      assertThat(longEnum.docFreq()).isEqualTo(2);
      assertThat(longEnum.next()).isTrue();
      assertThat(longEnum.term()).isEqualTo(huge + "y");
    }
  }

  @Test
  void the_writer_rejects_terms_that_are_not_strictly_increasing() {
    final Path file = dir.resolve("unordered.tim");
    try (IndexOutput out = new IndexOutput(file)) {
      final TermDictionaryWriter writer = new TermDictionaryWriter(out);
      writer.startField();
      writer.addTerm("b", new TermMeta(1, 1, 0, -1));
      assertThatThrownBy(() -> writer.addTerm("a", new TermMeta(1, 1, 1, -1)))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> writer.addTerm("b", new TermMeta(1, 1, 1, -1)))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }
}
