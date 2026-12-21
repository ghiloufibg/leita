package dev.leita.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.IndexSettings;
import dev.leita.core.LeitaIndexException;
import dev.leita.core.LeitaMappingException;
import dev.leita.core.Mapping;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexWriterTest {

  @TempDir Path dir;

  private static IndexSettings manualRefresh() {
    return IndexSettings.defaults().withRefreshIntervalMillis(0).withMergeFactor(1000);
  }

  private static Mapping mapping() {
    return Mapping.EMPTY.with(FieldMapping.of("count", FieldType.LONG));
  }

  private static Map<String, Object> doc(final int n) {
    return Map.of("title", "document number " + n, "count", n);
  }

  private static Set<String> liveIds(final IndexWriter writer) {
    final Set<String> ids = new HashSet<>();
    try (Snapshot snapshot = writer.acquireSnapshot()) {
      for (final SegmentReader reader : snapshot.readers()) {
        for (int doc = 0; doc < reader.maxDoc(); doc++) {
          if (reader.liveDocs().isLive(doc)) {
            ids.add(SegmentReaders.id(reader, doc));
          }
        }
      }
    }
    return ids;
  }

  @Test
  void writes_become_searchable_on_refresh_and_are_readable_immediately() {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping())) {
      writer.index("a", doc(1));
      writer.index("b", doc(2));
      assertThat(writer.get("a")).containsEntry("count", 1L);
      assertThat(liveIds(writer)).isEmpty();
      writer.refresh();
      assertThat(liveIds(writer)).containsExactlyInAnyOrder("a", "b");
      assertThat(writer.get("zzz")).isNull();
    }
  }

  @Test
  void update_replaces_the_previous_version_and_delete_removes_it() {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping())) {
      assertThat(writer.index("a", doc(1)).existed()).isFalse();
      writer.refresh();
      assertThat(writer.index("a", doc(2)).existed()).isTrue();
      assertThat(writer.index("a", doc(3)).existed()).isTrue();
      writer.refresh();
      assertThat(liveIds(writer)).containsExactly("a");
      assertThat(writer.get("a")).containsEntry("count", 3L);
      assertThat(writer.delete("a").existed()).isTrue();
      assertThat(writer.delete("a").existed()).isFalse();
      writer.refresh();
      assertThat(liveIds(writer)).isEmpty();
      assertThat(writer.get("a")).isNull();
    }
  }

  @Test
  void a_snapshot_is_a_stable_point_in_time_view() {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping())) {
      writer.index("a", doc(1));
      writer.refresh();
      try (Snapshot before = writer.acquireSnapshot()) {
        writer.delete("a");
        writer.index("b", doc(2));
        writer.refresh();
        assertThat(before.numDocs()).isEqualTo(1);
        try (Snapshot after = writer.acquireSnapshot()) {
          assertThat(after.numDocs()).isEqualTo(1);
          assertThat(after.version()).isGreaterThan(before.version());
        }
      }
    }
  }

  @Test
  void flush_and_reopen_restore_documents_deletions_and_dynamic_mapping() {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping())) {
      for (int i = 0; i < 50; i++) {
        writer.index("d" + i, Map.of("title", "number " + i, "count", i, "extra", "text " + i));
      }
      writer.flush();
      writer.delete("d3");
      writer.index("d4", Map.of("title", "changed", "count", 4));
    }
    try (IndexWriter reopened = IndexWriter.open(dir, manualRefresh(), Mapping.EMPTY)) {
      assertThat(liveIds(reopened)).hasSize(49).doesNotContain("d3").contains("d4");
      assertThat(reopened.get("d4")).containsEntry("title", "changed");
      assertThat(reopened.mapping().get("extra").type()).isEqualTo(FieldType.TEXT);
      assertThat(reopened.mapping().get("extra.keyword")).isNotNull();
      assertThat(reopened.mapping().get("count").type()).isEqualTo(FieldType.LONG);
    }
  }

  /** Copies the directory while a writer is open: the files a crash at this moment would leave. */
  private Path crashImage(final Path source, final String name) throws IOException {
    final Path target = dir.resolveSibling(dir.getFileName() + "-" + name);
    try (Stream<Path> files = Files.walk(source)) {
      for (final Path file : (Iterable<Path>) files::iterator) {
        final Path copy = target.resolve(source.relativize(file).toString());
        if (file.getFileName().toString().equals("write.lock")) {
          continue;
        }
        if (Files.isDirectory(file)) {
          Files.createDirectories(copy);
        } else {
          Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
    return target;
  }

  @Test
  void a_crash_after_acknowledged_writes_loses_nothing_because_the_translog_is_replayed()
      throws IOException {
    final Path index = dir.resolve("index");
    final Path image;
    try (IndexWriter writer = IndexWriter.open(index, manualRefresh(), mapping())) {
      for (int i = 0; i < 40; i++) {
        writer.index("d" + i, doc(i));
      }
      writer.flush();
      for (int i = 40; i < 70; i++) {
        writer.index("d" + i, doc(i));
      }
      writer.refresh();
      writer.delete("d5");
      writer.delete("d45");
      writer.index("d6", Map.of("title", "rewritten", "count", 600));
      image = crashImage(index, "crash");
    }
    try (IndexWriter recovered = IndexWriter.open(image, manualRefresh(), Mapping.EMPTY)) {
      final Set<String> ids = liveIds(recovered);
      assertThat(ids).hasSize(68).doesNotContain("d5", "d45").contains("d6", "d69", "d0");
      assertThat(recovered.get("d6")).containsEntry("count", 600L);
    }
  }

  @Test
  void a_crash_before_the_first_flush_still_recovers_everything_and_the_initial_mapping()
      throws IOException {
    final Path index = dir.resolve("fresh");
    final Path image;
    try (IndexWriter writer = IndexWriter.open(index, manualRefresh(), mapping())) {
      writer.index("a", doc(1));
      writer.index("b", doc(2));
      writer.refresh();
      writer.index("c", doc(3));
      image = crashImage(index, "fresh-crash");
    }
    try (IndexWriter recovered = IndexWriter.open(image, manualRefresh(), Mapping.EMPTY)) {
      assertThat(liveIds(recovered)).containsExactlyInAnyOrder("a", "b", "c");
      assertThat(recovered.mapping().get("count").type()).isEqualTo(FieldType.LONG);
    }
  }

  @Test
  void orphaned_segment_files_from_a_crash_are_removed_on_open() throws IOException {
    final Path index = dir.resolve("orphans");
    final Path image;
    try (IndexWriter writer = IndexWriter.open(index, manualRefresh(), mapping())) {
      writer.index("a", doc(1));
      writer.flush();
      writer.index("b", doc(2));
      writer.refresh();
      image = crashImage(index, "orphans-crash");
    }
    try (Stream<Path> files = Files.list(image)) {
      assertThat(files.map(f -> f.getFileName().toString()).filter(n -> n.startsWith("s1.")))
          .isNotEmpty();
    }
    try (IndexWriter recovered = IndexWriter.open(image, manualRefresh(), Mapping.EMPTY)) {
      assertThat(liveIds(recovered)).containsExactlyInAnyOrder("a", "b");
    }
  }

  @Test
  void bulk_reports_rejected_documents_without_stopping_the_batch() {
    final IndexSettings settings = manualRefresh().withMaxDocumentBytes(2000);
    try (IndexWriter writer = IndexWriter.open(dir, settings, mapping())) {
      final List<IndexWriter.WriteResult> results =
          writer.bulk(
              List.of(
                  Operation.index("ok-1", doc(1)),
                  Operation.index("bad-type", Map.of("count", "not a number")),
                  Operation.index("huge", Map.of("title", "x".repeat(5000))),
                  Operation.index("", doc(2)),
                  Operation.index("ok-2", doc(3))));
      assertThat(results.get(0).failed()).isFalse();
      assertThat(results.get(1).error()).isInstanceOf(LeitaMappingException.class);
      assertThat(results.get(2).error())
          .isInstanceOf(LeitaIndexException.class)
          .hasMessageContaining("larger than");
      assertThat(results.get(3).error()).isInstanceOf(LeitaIndexException.class);
      assertThat(results.get(4).failed()).isFalse();
      writer.refresh();
      assertThat(liveIds(writer)).containsExactlyInAnyOrder("ok-1", "ok-2");
    }
  }

  @Test
  void rejected_writes_are_not_replayed_after_a_restart() {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping())) {
      writer.index("a", Map.of("count", "oops"));
      writer.index("b", doc(1));
    }
    try (IndexWriter reopened = IndexWriter.open(dir, manualRefresh(), Mapping.EMPTY)) {
      assertThat(liveIds(reopened)).containsExactly("b");
    }
  }

  @Test
  void a_mapping_conflict_is_reported_for_the_second_type() {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), Mapping.EMPTY)) {
      assertThat(writer.index("a", Map.of("value", 5)).failed()).isFalse();
      assertThat(writer.index("b", Map.of("value", "text")).error())
          .isInstanceOf(LeitaMappingException.class)
          .hasMessageContaining("value");
      assertThat(writer.index("c", Map.of("value", 2.5)).error())
          .isInstanceOf(LeitaMappingException.class);
    }
  }

  @Test
  void a_second_writer_on_the_same_directory_is_refused() {
    try (IndexWriter first = IndexWriter.open(dir, manualRefresh(), mapping())) {
      assertThatThrownBy(() -> IndexWriter.open(dir, manualRefresh(), mapping()))
          .isInstanceOf(LeitaIndexException.class)
          .hasMessageContaining("locked");
      first.index("a", doc(1));
    }
    try (IndexWriter again = IndexWriter.open(dir, manualRefresh(), mapping())) {
      assertThat(again.get("a")).isNotNull();
    }
  }

  @Test
  void using_a_closed_writer_is_an_error() {
    final IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping());
    writer.close();
    assertThatThrownBy(() -> writer.index("a", doc(1))).isInstanceOf(LeitaIndexException.class);
    assertThatThrownBy(writer::refresh).isInstanceOf(LeitaIndexException.class);
    writer.close();
  }

  @Test
  void force_merge_compacts_segments_drops_deleted_documents_and_removes_old_files()
      throws IOException {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping())) {
      for (int batch = 0; batch < 6; batch++) {
        for (int i = 0; i < 20; i++) {
          writer.index("d" + (batch * 20 + i), doc(batch * 20 + i));
        }
        writer.refresh();
      }
      for (int i = 0; i < 120; i += 3) {
        writer.delete("d" + i);
      }
      assertThat(writer.stats().segments()).isEqualTo(6);
      writer.forceMerge(1);
      writer.flush();
      final IndexWriter.Stats stats = writer.stats();
      assertThat(stats.segments()).isEqualTo(1);
      assertThat(stats.liveDocs()).isEqualTo(80);
      assertThat(stats.deletedDocs()).isZero();
      assertThat(liveIds(writer)).hasSize(80).doesNotContain("d0", "d3").contains("d1");
      try (Stream<Path> files = Files.list(dir)) {
        assertThat(
                files.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".tim")).count())
            .isEqualTo(1);
      }
    }
  }

  @Test
  void the_background_merge_policy_keeps_the_segment_count_bounded() throws Exception {
    final IndexSettings settings = manualRefresh().withMergeFactor(4);
    try (IndexWriter writer = IndexWriter.open(dir, settings, mapping())) {
      for (int batch = 0; batch < 40; batch++) {
        writer.index("d" + batch, doc(batch));
        writer.refresh();
      }
      final long deadline = System.currentTimeMillis() + 20_000;
      while (writer.stats().segments() > 12 && System.currentTimeMillis() < deadline) {
        Thread.sleep(50);
      }
      assertThat(writer.stats().segments()).isLessThanOrEqualTo(12);
      assertThat(liveIds(writer)).hasSize(40);
    }
  }

  @Test
  void searches_keep_a_consistent_view_while_merges_and_deletions_happen() throws Exception {
    final IndexSettings settings = manualRefresh().withMergeFactor(3);
    final ExecutorService pool = Executors.newFixedThreadPool(3);
    try (IndexWriter writer = IndexWriter.open(dir, settings, mapping())) {
      for (int i = 0; i < 60; i++) {
        writer.index("stable-" + i, doc(i));
        if (i % 5 == 4) {
          writer.refresh();
        }
      }
      writer.refresh();
      final AtomicBoolean stop = new AtomicBoolean();
      final List<Future<Integer>> readers = new ArrayList<>();
      for (int t = 0; t < 2; t++) {
        readers.add(
            pool.submit(
                () -> {
                  int checks = 0;
                  while (!stop.get()) {
                    try (Snapshot snapshot = writer.acquireSnapshot()) {
                      int stable = 0;
                      for (final SegmentReader reader : snapshot.readers()) {
                        for (int doc = 0; doc < reader.maxDoc(); doc++) {
                          if (reader.liveDocs().isLive(doc)
                              && SegmentReaders.id(reader, doc).startsWith("stable-")) {
                            stable++;
                            reader.source(doc);
                          }
                        }
                      }
                      assertThat(stable).isEqualTo(60);
                    }
                    checks++;
                  }
                  return checks;
                }));
      }
      for (int round = 0; round < 25; round++) {
        writer.index("churn-" + round, doc(round));
        writer.refresh();
        if (round % 4 == 0) {
          writer.delete("churn-" + (round - 1));
        }
      }
      writer.forceMerge(2);
      stop.set(true);
      for (final Future<Integer> reader : readers) {
        assertThat(reader.get()).isPositive();
      }
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void documents_deleted_while_a_merge_runs_stay_deleted_in_the_merged_segment() throws Exception {
    try (IndexWriter writer = IndexWriter.open(dir, manualRefresh(), mapping())) {
      for (int batch = 0; batch < 4; batch++) {
        for (int i = 0; i < 50; i++) {
          writer.index("d" + (batch * 50 + i), doc(i));
        }
        writer.refresh();
      }
      final ExecutorService pool = Executors.newSingleThreadExecutor();
      try {
        final Future<?> merge = pool.submit(() -> writer.forceMerge(1));
        for (int i = 0; i < 200; i += 2) {
          writer.delete("d" + i);
        }
        merge.get();
      } finally {
        pool.shutdownNow();
      }
      writer.refresh();
      final Set<String> ids = liveIds(writer);
      assertThat(ids).hasSize(100);
      for (int i = 0; i < 200; i++) {
        assertThat(ids.contains("d" + i)).as("d%d", i).isEqualTo(i % 2 == 1);
      }
    }
  }

  @Test
  void the_background_refresh_makes_writes_visible_without_an_explicit_refresh() throws Exception {
    final IndexSettings settings = IndexSettings.defaults().withRefreshIntervalMillis(50);
    try (IndexWriter writer = IndexWriter.open(dir, settings, mapping())) {
      writer.index("a", doc(1));
      final long deadline = System.currentTimeMillis() + 10_000;
      while (liveIds(writer).isEmpty() && System.currentTimeMillis() < deadline) {
        Thread.sleep(25);
      }
      assertThat(liveIds(writer)).containsExactly("a");
    }
  }
}
