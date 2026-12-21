package dev.leita.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.Mapping;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommitAndSegmentFilesTest {

  @TempDir Path dir;

  private static Mapping mapping() {
    return Mapping.EMPTY
        .with(FieldMapping.text("title", "english"))
        .with(FieldMapping.of("price", FieldType.DOUBLE))
        .with(new FieldMapping("title.keyword", FieldType.KEYWORD, null, 256));
  }

  @Test
  void a_commit_round_trips_and_the_newest_generation_wins() {
    CommitFormat.write(dir, new CommitPoint(1, 0, 3, mapping(), List.of()));
    final CommitPoint second =
        new CommitPoint(
            2,
            7,
            9,
            mapping(),
            List.of(
                new CommitPoint.SegmentCommit("s1", 3, 120),
                new CommitPoint.SegmentCommit("s2", 0, 5)));
    CommitFormat.write(dir, second);
    final CommitPoint read = CommitFormat.readLatest(dir).orElseThrow();
    assertThat(read.generation()).isEqualTo(2);
    assertThat(read.translogGeneration()).isEqualTo(7);
    assertThat(read.nextSegmentNumber()).isEqualTo(9);
    assertThat(read.segments()).isEqualTo(second.segments());
    assertThat(read.mapping().get("title")).isEqualTo(FieldMapping.text("title", "english"));
    assertThat(read.mapping().get("title.keyword").ignoreAbove()).isEqualTo(256);
    assertThat(read.mapping().get("price").type()).isEqualTo(FieldType.DOUBLE);
  }

  @Test
  void a_directory_without_commit_has_none_and_a_leftover_temp_file_is_ignored()
      throws IOException {
    assertThat(CommitFormat.readLatest(dir)).isEmpty();
    Files.writeString(dir.resolve("segments_5.tmp"), "half written");
    assertThat(CommitFormat.readLatest(dir)).isEmpty();
  }

  @Test
  void a_corrupted_commit_is_rejected() throws IOException {
    CommitFormat.write(dir, new CommitPoint(1, 0, 0, mapping(), List.of()));
    final Path file = dir.resolve(CommitFormat.fileName(1));
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.seek(30);
      final int value = raf.read();
      raf.seek(30);
      raf.write(value ^ 0x01);
    }
    assertThatThrownBy(() -> CommitFormat.readLatest(dir))
        .isInstanceOf(LeitaCorruptionException.class);
  }

  private DiskSegment flushedSegment(final String name) {
    final MemoryIndex buffer = new MemoryIndex();
    Mapping mapping = mapping();
    for (int i = 0; i < 30; i++) {
      final DocumentParser.Result parsed =
          DocumentParser.parse(
              "d" + i, Map.of("title", "running dogs number " + i, "price", i * 1.5), mapping);
      mapping = parsed.mapping();
      buffer.addDocument(parsed.document());
    }
    SegmentWriter.write(dir, name, List.of(buffer.reader(name)), true);
    return DiskSegment.open(dir, name, true);
  }

  @Test
  void a_written_segment_reopens_with_its_contents() {
    final DiskSegment segment = flushedSegment("s0");
    try {
      final SegmentReader reader = segment.reader(LiveDocs.all(segment.maxDoc()));
      assertThat(segment.maxDoc()).isEqualTo(30);
      assertThat(reader.fieldNames()).contains("_id", "title", "title.keyword", "price");
      assertThat(SegmentReaders.id(reader, 7)).isEqualTo("d7");
      assertThat(SegmentReaders.lookupId(reader, "d12")).isEqualTo(12);
      assertThat(SegmentReaders.lookupId(reader, "absent")).isEqualTo(-1);
      assertThat(reader.source(3)).containsEntry("title", "running dogs number 3");
      assertThat(reader.field("price").numericValues().count(4)).isEqualTo(1);
    } finally {
      segment.decRef();
    }
  }

  @Test
  void flipping_a_byte_in_any_segment_file_is_detected_on_open() throws IOException {
    flushedSegment("s0").decRef();
    for (final String extension : new String[] {"si", "tim", "doc", "pos", "nrm", "dvd", "fdt"}) {
      final Path file = dir.resolve("s0." + extension);
      final byte[] original = Files.readAllBytes(file);
      final byte[] damaged = original.clone();
      damaged[original.length / 2] ^= 0x40;
      Files.write(file, damaged);
      assertThatThrownBy(() -> DiskSegment.open(dir, "s0", true))
          .as("damage to .%s", extension)
          .isInstanceOf(LeitaCorruptionException.class);
      Files.write(file, original);
    }
    DiskSegment.open(dir, "s0", true).decRef();
  }

  @Test
  void a_truncated_segment_file_is_detected_on_open() throws IOException {
    flushedSegment("s0").decRef();
    final Path file = dir.resolve("s0.doc");
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(raf.length() - 20);
    }
    assertThatThrownBy(() -> DiskSegment.open(dir, "s0", true))
        .isInstanceOf(LeitaCorruptionException.class);
  }

  @Test
  void a_missing_segment_file_fails_to_open_without_leaking_the_mapping() throws IOException {
    flushedSegment("s0").decRef();
    Files.delete(dir.resolve("s0.pos"));
    assertThatThrownBy(() -> DiskSegment.open(dir, "s0", true))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void the_mapping_is_released_with_the_last_reference() {
    final DiskSegment segment = flushedSegment("s0");
    final SegmentReader reader = segment.reader(LiveDocs.all(segment.maxDoc()));
    final boolean[] closed = {false};
    segment.setOnClose(() -> closed[0] = true);
    segment.incRef();
    segment.decRef();
    assertThat(closed[0]).isFalse();
    assertThat(reader.source(0)).isNotEmpty();
    segment.decRef();
    assertThat(closed[0]).isTrue();
    assertThat(segment.tryIncRef()).isFalse();
    assertThatThrownBy(() -> reader.source(0)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(segment::decRef).isInstanceOf(IllegalStateException.class);
  }
}
