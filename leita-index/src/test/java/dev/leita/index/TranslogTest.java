package dev.leita.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.LeitaCorruptionException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TranslogTest {

  @TempDir Path dir;

  private static Operation index(final int n) {
    return Operation.index("doc-" + n, Map.of("n", (long) n, "text", "value " + n));
  }

  private Path onlyFile() throws IOException {
    try (var files = Files.list(dir)) {
      return files.sorted().reduce((first, second) -> second).orElseThrow();
    }
  }

  @Test
  void operations_are_recovered_in_order_across_generations() {
    try (Translog translog = Translog.open(dir, 0)) {
      translog.add(index(1));
      translog.add(Operation.delete("doc-1"));
      translog.roll();
      translog.add(index(2));
      translog.sync();
    }
    final List<Operation> recovered = Translog.recover(dir, 0);
    assertThat(recovered).extracting(Operation::id).containsExactly("doc-1", "doc-1", "doc-2");
    assertThat(recovered)
        .extracting(Operation::type)
        .containsExactly(Operation.Type.INDEX, Operation.Type.DELETE, Operation.Type.INDEX);
    assertThat(recovered.get(0).source()).containsEntry("n", 1L).containsEntry("text", "value 1");
  }

  @Test
  void recovery_starts_from_the_requested_generation_and_trim_removes_older_files()
      throws IOException {
    try (Translog translog = Translog.open(dir, 0)) {
      translog.add(index(1));
      translog.roll();
      translog.add(index(2));
      final long third = translog.roll();
      translog.add(index(3));
      translog.trimBefore(third);
    }
    assertThat(Translog.recover(dir, 0)).extracting(Operation::id).containsExactly("doc-3");
    try (var files = Files.list(dir)) {
      assertThat(files.count()).isEqualTo(1);
    }
  }

  @Test
  void a_reopened_translog_never_appends_to_an_old_generation() {
    try (Translog first = Translog.open(dir, 0)) {
      first.add(index(1));
    }
    try (Translog second = Translog.open(dir, 0)) {
      assertThat(second.generation()).isEqualTo(1);
      second.add(index(2));
    }
    assertThat(Translog.recover(dir, 0))
        .extracting(Operation::id)
        .containsExactly("doc-1", "doc-2");
  }

  @Test
  void a_torn_tail_record_is_dropped_and_the_file_repaired() throws IOException {
    try (Translog translog = Translog.open(dir, 0)) {
      translog.add(index(1));
      translog.add(index(2));
      translog.add(index(3));
    }
    final Path file = onlyFile();
    final long full = Files.size(file);
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(full - 5);
    }
    assertThat(Translog.recover(dir, 0))
        .extracting(Operation::id)
        .containsExactly("doc-1", "doc-2");
    assertThat(Files.size(file)).isLessThan(full - 5);
    assertThat(Translog.recover(dir, 0)).as("recovery is repeatable").hasSize(2);
  }

  @Test
  void a_corrupted_record_in_the_middle_of_the_newest_file_is_not_silently_skipped()
      throws IOException {
    try (Translog translog = Translog.open(dir, 0)) {
      for (int i = 0; i < 10; i++) {
        translog.add(index(i));
      }
    }
    final Path file = onlyFile();
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.seek(Files.size(file) / 3);
      final int value = raf.read();
      raf.seek(Files.size(file) / 3);
      raf.write(value ^ 0xFF);
    }
    assertThatThrownBy(() -> Translog.recover(dir, 0)).isInstanceOf(LeitaCorruptionException.class);
  }

  @Test
  void damage_in_an_older_generation_is_corruption() throws IOException {
    final Path older;
    try (Translog translog = Translog.open(dir, 0)) {
      translog.add(index(1));
      translog.add(index(2));
      older = onlyFile();
      translog.roll();
      translog.add(index(3));
    }
    try (RandomAccessFile raf = new RandomAccessFile(older.toFile(), "rw")) {
      raf.setLength(Files.size(older) - 4);
    }
    assertThatThrownBy(() -> Translog.recover(dir, 0)).isInstanceOf(LeitaCorruptionException.class);
  }

  @Test
  void a_newest_file_with_a_partial_header_is_discarded() throws IOException {
    try (Translog translog = Translog.open(dir, 0)) {
      translog.add(index(1));
      translog.roll();
    }
    final Path newest = onlyFile();
    try (RandomAccessFile raf = new RandomAccessFile(newest.toFile(), "rw")) {
      raf.setLength(6);
    }
    assertThat(Translog.recover(dir, 0)).extracting(Operation::id).containsExactly("doc-1");
  }

  @Test
  void a_missing_directory_recovers_nothing() {
    assertThat(Translog.recover(dir.resolve("absent"), 0)).isEmpty();
  }
}
