package dev.leita.index;

import dev.leita.codec.ByteReader;
import dev.leita.codec.CodecUtil;
import dev.leita.codec.IndexOutput;
import dev.leita.codec.MappedFile;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.Mapping;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Reads and writes the {@code segments_N} files. A commit becomes visible by an atomic rename. */
public final class CommitFormat {

  private static final String CODEC = "LeitaCommit";
  private static final int VERSION = 1;
  private static final Pattern FILE = Pattern.compile("segments_(\\d+)");

  private CommitFormat() {}

  public static String fileName(final long generation) {
    return "segments_" + generation;
  }

  public static void write(final Path dir, final CommitPoint commit) {
    final Path temporary = dir.resolve(fileName(commit.generation()) + ".tmp");
    try (IndexOutput out = new IndexOutput(temporary)) {
      CodecUtil.writeHeader(out, CODEC, VERSION);
      out.writeVLong(commit.generation());
      out.writeVLong(commit.translogGeneration());
      out.writeVLong(commit.nextSegmentNumber());
      out.writeVInt(commit.mapping().fields().size());
      for (final FieldMapping field : commit.mapping().fields().values()) {
        out.writeString(field.name());
        out.writeString(field.type().name());
        out.writeString(field.analyzer() == null ? "" : field.analyzer());
        out.writeVInt(field.ignoreAbove());
      }
      out.writeVInt(commit.segments().size());
      for (final CommitPoint.SegmentCommit segment : commit.segments()) {
        out.writeString(segment.name());
        out.writeVLong(segment.deletionGeneration());
        out.writeVInt(segment.maxDoc());
      }
      CodecUtil.writeFooter(out);
      out.sync();
    }
    try {
      Files.move(
          temporary, dir.resolve(fileName(commit.generation())), StandardCopyOption.ATOMIC_MOVE);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot publish commit " + commit.generation(), e);
    }
  }

  /** The newest commit, or empty for a directory that was never committed. */
  public static Optional<CommitPoint> readLatest(final Path dir) {
    long latest = -1;
    try (Stream<Path> files = Files.list(dir)) {
      for (final Path file : (Iterable<Path>) files::iterator) {
        final Matcher matcher = FILE.matcher(file.getFileName().toString());
        if (matcher.matches()) {
          latest = Math.max(latest, Long.parseLong(matcher.group(1)));
        }
      }
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot list " + dir, e);
    }
    return latest < 0 ? Optional.empty() : Optional.of(read(dir, latest));
  }

  static CommitPoint read(final Path dir, final long generation) {
    final String name = fileName(generation);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment file = MappedFile.map(dir.resolve(name), arena);
      CodecUtil.verifyChecksum(file, name);
      final ByteReader in = new ByteReader(file, CodecUtil.checkHeader(file, name, CODEC, VERSION));
      final long storedGeneration = in.readVLong();
      if (storedGeneration != generation) {
        throw new LeitaCorruptionException(name + " claims generation " + storedGeneration);
      }
      final long translogGeneration = in.readVLong();
      final long nextSegment = in.readVLong();
      Mapping mapping = Mapping.EMPTY;
      final int fieldCount = in.readVInt();
      for (int i = 0; i < fieldCount; i++) {
        final String field = in.readString();
        final FieldType type = FieldType.valueOf(in.readString());
        final String analyzer = in.readString();
        mapping =
            mapping.with(
                new FieldMapping(field, type, analyzer.isEmpty() ? null : analyzer, in.readVInt()));
      }
      final List<CommitPoint.SegmentCommit> segments = new ArrayList<>();
      final int segmentCount = in.readVInt();
      for (int i = 0; i < segmentCount; i++) {
        segments.add(new CommitPoint.SegmentCommit(in.readString(), in.readVLong(), in.readVInt()));
      }
      return new CommitPoint(generation, translogGeneration, nextSegment, mapping, segments);
    }
  }
}
