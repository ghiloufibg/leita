package dev.leita.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CorpusAndWorkloadTest {

  @TempDir Path dir;

  private static Corpus tiny() {
    final List<BenchDoc> docs = new ArrayList<>();
    final String[] words = {
      "alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet"
    };
    for (int i = 0; i < 60; i++) {
      final StringBuilder body = new StringBuilder();
      for (int w = 0; w < 30; w++) {
        body.append(words[(i + w * 7 + w * w) % words.length]).append(w % 5 == 0 ? "ing " : " ");
      }
      docs.add(new BenchDoc("d" + i, "title " + i, body.toString().trim(), "cat" + (i % 3)));
    }
    return new Corpus() {
      @Override
      public String name() {
        return "tiny";
      }

      @Override
      public List<BenchDoc> documents() {
        return docs;
      }
    };
  }

  @Test
  void a_scaled_corpus_reaches_the_requested_size_deterministically() {
    final Corpus scaled = new ScaledCorpus(tiny(), 500, 7);
    final List<BenchDoc> first = scaled.documents();
    final List<BenchDoc> second = new ScaledCorpus(tiny(), 500, 7).documents();
    assertThat(first).hasSize(500).isEqualTo(second);
    assertThat(first.stream().map(BenchDoc::id)).doesNotHaveDuplicates();
    assertThat(first.get(499).body().split(" ")).hasSizeGreaterThan(10);
    assertThat(new ScaledCorpus(tiny(), 10, 7).documents()).hasSize(10);
    assertThat(scaled.name()).isEqualTo("tiny-500");
  }

  @Test
  void paragraphs_are_cut_from_gutenberg_text_without_the_license_boilerplate() {
    final String text =
        "header\n*** START OF THE PROJECT ***\n\nIt was the best of times, it was the worst of times.\n\ntoo short\n\n"
            + "Call me Ishmael. Some years ago, never mind how long precisely.\n\n*** END OF THE PROJECT ***\nlicense text that must not appear";
    final List<BenchDoc> docs = GutenbergCorpus.paragraphs("b1", text);
    assertThat(docs).hasSize(2);
    assertThat(docs.get(0).body()).startsWith("It was the best");
    assertThat(docs.get(1).id()).isEqualTo("b1-1");
    assertThat(docs).noneMatch(d -> d.body().contains("license"));
  }

  @Test
  void a_line_corpus_reads_title_and_text_and_skips_malformed_lines() throws IOException {
    final Path file = dir.resolve("abstracts.tsv");
    Files.writeString(
        file, "Dune\tA desert planet.\nno tab here\n\tmissing title\nEmma\tA matchmaker.\n");
    final List<BenchDoc> docs = new LineCorpus(file, 10).documents();
    assertThat(docs).extracting(BenchDoc::title).containsExactly("Dune", "Emma");
    assertThat(new LineCorpus(file, 1).documents()).hasSize(1);
  }

  @Test
  void the_workload_covers_every_named_query_with_terms_that_exist_in_the_corpus() {
    final Map<String, Workload.Named> workload =
        Workload.build(new ScaledCorpus(tiny(), 300, 3).documents());
    assertThat(workload.keySet()).containsExactlyElementsOf(Workload.names());
    assertThat(workload.get("or-three-top100").size()).isEqualTo(100);
    assertThat(workload.get("term-frequent").query().toString()).contains("body");
  }
}
