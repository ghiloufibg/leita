package dev.leita.index;

import dev.leita.codec.TermDictionaryWriter;
import dev.leita.core.FieldMapping;
import java.util.List;

/**
 * Describes one on-disk segment: its size and where each field's data sits in the segment files.
 */
public record SegmentInfo(String name, int maxDoc, List<FieldInfo> fields) {

  public static final String[] EXTENSIONS = {"si", "tim", "doc", "pos", "nrm", "dvd", "fdt"};

  public SegmentInfo {
    fields = List.copyOf(fields);
  }

  /** Offsets are -1 when the field type has no such structure. */
  public record FieldInfo(
      FieldMapping mapping,
      int docCount,
      long sumLength,
      TermDictionaryWriter.FieldDictionary dictionary,
      long normsStart,
      long docValuesStart) {}

  public static String fileName(final String segment, final String extension) {
    return segment + "." + extension;
  }
}
