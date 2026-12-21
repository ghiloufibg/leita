package dev.leita.index;

import dev.leita.codec.ByteReader;
import dev.leita.codec.CodecUtil;
import dev.leita.codec.IndexOutput;
import dev.leita.codec.MappedFile;
import dev.leita.codec.TermDictionaryWriter;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class SegmentInfoFormat {

  private static final String CODEC = "LeitaSegmentInfo";
  private static final int VERSION = 1;

  private SegmentInfoFormat() {}

  static void write(final Path dir, final SegmentInfo info, final boolean sync) {
    final Path file = dir.resolve(SegmentInfo.fileName(info.name(), "si"));
    try (IndexOutput out = new IndexOutput(file)) {
      CodecUtil.writeHeader(out, CODEC, VERSION);
      out.writeString(info.name());
      out.writeInt(info.maxDoc());
      out.writeVInt(info.fields().size());
      for (final SegmentInfo.FieldInfo field : info.fields()) {
        writeField(out, field);
      }
      CodecUtil.writeFooter(out);
      if (sync) {
        out.sync();
      }
    }
  }

  private static void writeField(final IndexOutput out, final SegmentInfo.FieldInfo field) {
    final FieldMapping mapping = field.mapping();
    out.writeString(mapping.name());
    out.writeString(mapping.type().name());
    out.writeString(mapping.analyzer() == null ? "" : mapping.analyzer());
    out.writeVInt(mapping.ignoreAbove());
    out.writeVInt(field.docCount());
    out.writeVLong(field.sumLength());
    out.writeVLong(field.normsStart() + 1);
    out.writeVLong(field.docValuesStart() + 1);
    final boolean hasDictionary = field.dictionary() != null;
    out.writeByte((byte) (hasDictionary ? 1 : 0));
    if (hasDictionary) {
      out.writeVLong(field.dictionary().start());
      out.writeVLong(field.dictionary().termCount());
      out.writeVLong(field.dictionary().indexStart());
    }
  }

  static SegmentInfo read(final Path dir, final String segment, final boolean verify) {
    final String fileName = SegmentInfo.fileName(segment, "si");
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment file = MappedFile.map(dir.resolve(fileName), arena);
      if (verify) {
        CodecUtil.verifyChecksum(file, fileName);
      }
      final ByteReader in =
          new ByteReader(file, CodecUtil.checkHeader(file, fileName, CODEC, VERSION));
      final String name = in.readString();
      final int maxDoc = in.readInt();
      final int fieldCount = in.readVInt();
      final List<SegmentInfo.FieldInfo> fields = new ArrayList<>();
      for (int i = 0; i < fieldCount; i++) {
        fields.add(readField(in));
      }
      return new SegmentInfo(name, maxDoc, fields);
    }
  }

  private static SegmentInfo.FieldInfo readField(final ByteReader in) {
    final String name = in.readString();
    final FieldType type = FieldType.valueOf(in.readString());
    final String analyzer = in.readString();
    final int ignoreAbove = in.readVInt();
    final FieldMapping mapping =
        new FieldMapping(name, type, analyzer.isEmpty() ? null : analyzer, ignoreAbove);
    final int docCount = in.readVInt();
    final long sumLength = in.readVLong();
    final long normsStart = in.readVLong() - 1;
    final long docValuesStart = in.readVLong() - 1;
    TermDictionaryWriter.FieldDictionary dictionary = null;
    if (in.readByte() == 1) {
      dictionary =
          new TermDictionaryWriter.FieldDictionary(in.readVLong(), in.readVLong(), in.readVLong());
    }
    return new SegmentInfo.FieldInfo(
        mapping, docCount, sumLength, dictionary, normsStart, docValuesStart);
  }
}
