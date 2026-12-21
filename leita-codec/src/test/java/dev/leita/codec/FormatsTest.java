package dev.leita.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.LeitaIndexException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FormatsTest {

  @TempDir Path dir;

  private Path writeSimpleFile(final String name) {
    final Path file = dir.resolve(name);
    try (IndexOutput out = new IndexOutput(file)) {
      CodecUtil.writeHeader(out, "simple", 3);
      for (int i = 0; i < 5000; i++) {
        out.writeVInt(i * 31);
      }
      CodecUtil.writeFooter(out);
    }
    return file;
  }

  @Test
  void variable_length_and_fixed_ints_round_trip() throws IOException {
    final Path file = dir.resolve("ints");
    final long[] longs = {
      0, 1, 127, 128, 16_383, 16_384, Integer.MAX_VALUE, Long.MAX_VALUE, 1L << 35
    };
    try (IndexOutput out = new IndexOutput(file)) {
      for (final long value : longs) {
        out.writeVLong(value);
        out.writeLong(-value);
      }
      out.writeInt(-5);
      out.writeVInt(Integer.MAX_VALUE);
      out.writeString("héllo 😀");
      CodecUtil.writeFooter(out);
    }
    try (Arena arena = Arena.ofConfined()) {
      final ByteReader in = new ByteReader(MappedFile.map(file, arena), 0);
      for (final long value : longs) {
        assertThat(in.readVLong()).isEqualTo(value);
        assertThat(in.readLong()).isEqualTo(-value);
      }
      assertThat(in.readInt()).isEqualTo(-5);
      assertThat(in.readVInt()).isEqualTo(Integer.MAX_VALUE);
      assertThat(in.readString()).isEqualTo("héllo 😀");
    }
  }

  @Test
  void an_intact_file_passes_header_and_checksum_verification() {
    final Path file = writeSimpleFile("ok");
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(file, arena);
      CodecUtil.verifyChecksum(segment, "ok");
      assertThat(CodecUtil.checkHeader(segment, "ok", "simple", 3)).isPositive();
    }
  }

  @Test
  void a_flipped_byte_is_detected_by_the_checksum() throws IOException {
    final Path file = writeSimpleFile("flip");
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.seek(2000);
      final int original = raf.read();
      raf.seek(2000);
      raf.write(original ^ 0x10);
    }
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(file, arena);
      assertThatThrownBy(() -> CodecUtil.verifyChecksum(segment, "flip"))
          .isInstanceOf(LeitaCorruptionException.class)
          .hasMessageContaining("checksum");
    }
  }

  @Test
  void a_truncated_file_is_detected() throws IOException {
    final Path file = writeSimpleFile("cut");
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(raf.length() - 7);
    }
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(file, arena);
      assertThatThrownBy(() -> CodecUtil.verifyChecksum(segment, "cut"))
          .isInstanceOf(LeitaCorruptionException.class);
    }
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(5);
    }
    try (Arena arena = Arena.ofConfined()) {
      assertThatThrownBy(() -> MappedFile.map(file, arena))
          .isInstanceOf(LeitaCorruptionException.class);
    }
  }

  @Test
  void a_wrong_codec_version_or_magic_is_rejected() throws IOException {
    final Path file = writeSimpleFile("hdr");
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(file, arena);
      assertThatThrownBy(() -> CodecUtil.checkHeader(segment, "hdr", "other", 3))
          .isInstanceOf(LeitaCorruptionException.class);
      assertThatThrownBy(() -> CodecUtil.checkHeader(segment, "hdr", "simple", 4))
          .isInstanceOf(LeitaCorruptionException.class);
    }
    final Path garbage = dir.resolve("garbage");
    Files.write(garbage, new byte[64]);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(garbage, arena);
      assertThatThrownBy(() -> CodecUtil.checkHeader(segment, "garbage", "simple", 3))
          .isInstanceOf(LeitaCorruptionException.class)
          .hasMessageContaining("magic");
    }
  }

  @Test
  void stored_documents_round_trip_with_nested_values() {
    final Path file = dir.resolve("stored.fdt");
    final List<Map<String, Object>> docs = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      final Map<String, Object> doc = new LinkedHashMap<>();
      doc.put("title", "Doc é " + i);
      doc.put("n", (long) i * (i % 2 == 0 ? 1 : -1));
      doc.put("price", i / 4.0);
      doc.put("flags", List.of(true, false));
      doc.put("nested", Map.of("a", List.of(1L, 2L), "b", "x"));
      doc.put("none", null);
      docs.add(doc);
    }
    docs.add(new LinkedHashMap<>());
    try (IndexOutput out = new IndexOutput(file)) {
      CodecUtil.writeHeader(out, "stored", 1);
      final StoredFieldsFormat.Writer writer = new StoredFieldsFormat.Writer(out);
      docs.forEach(writer::addDoc);
      writer.finish();
      CodecUtil.writeFooter(out);
    }
    try (Arena arena = Arena.ofConfined()) {
      final StoredFieldsFormat.Reader reader =
          StoredFieldsFormat.reader(MappedFile.map(file, arena));
      for (int i = docs.size() - 1; i >= 0; i--) {
        assertThat(reader.source(i)).isEqualTo(docs.get(i));
      }
    }
  }

  @Test
  void unsupported_document_values_are_rejected() {
    assertThatThrownBy(() -> ValueCodec.encode(Map.of("bad", new Object())))
        .isInstanceOf(LeitaIndexException.class);
  }

  @Test
  void numeric_doc_values_and_norms_round_trip() {
    final Path file = dir.resolve("dv");
    final NormsFormatHolder holder = new NormsFormatHolder();
    final long[][] values = {{3, 9}, null, {-5}, {}, {Long.MIN_VALUE, Long.MAX_VALUE}};
    try (IndexOutput out = new IndexOutput(file)) {
      CodecUtil.writeHeader(out, "dv", 1);
      final DocValuesFormat.NumericWriter writer = new DocValuesFormat.NumericWriter();
      for (final long[] doc : values) {
        writer.addDoc(doc);
      }
      holder.dvStart = writer.write(out);
      holder.normsStart = NormsFormat.write(out, new int[] {4, 0, 7, 1, 2});
      CodecUtil.writeFooter(out);
    }
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(file, arena);
      final NumericDocValues dv =
          DocValuesFormat.numericReader(segment, holder.dvStart, values.length);
      assertThat(dv.count(0)).isEqualTo(2);
      assertThat(dv.value(0, 1)).isEqualTo(9);
      assertThat(dv.count(1)).isZero();
      assertThat(dv.value(2, 0)).isEqualTo(-5);
      assertThat(dv.count(3)).isZero();
      assertThat(dv.value(4, 0)).isEqualTo(Long.MIN_VALUE);
      assertThat(dv.value(4, 1)).isEqualTo(Long.MAX_VALUE);
      final Norms norms = NormsFormat.reader(segment, holder.normsStart);
      assertThat(
              new int[] {
                norms.length(0), norms.length(1), norms.length(2), norms.length(3), norms.length(4)
              })
          .containsExactly(4, 0, 7, 1, 2);
    }
  }

  @Test
  void live_docs_round_trip_and_reject_corruption() throws IOException {
    final Path file = dir.resolve("seg.1.liv");
    final long[] words = {0xFFFF_FFFF_0000_FFFFL, 0x3FL};
    LiveDocsFormat.write(file, 70, words);
    final LiveDocsFormat.Bits bits = LiveDocsFormat.read(file);
    assertThat(bits.maxDoc()).isEqualTo(70);
    assertThat(bits.words()).containsExactly(words);
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.seek(raf.length() - 20);
      raf.write(0x77);
    }
    assertThatThrownBy(() -> LiveDocsFormat.read(file))
        .isInstanceOf(LeitaCorruptionException.class);
  }

  private static final class NormsFormatHolder {
    long dvStart;
    long normsStart;
  }
}
