package dev.leita.index;

import dev.leita.codec.ByteBlockOutput;
import dev.leita.codec.ByteReader;
import dev.leita.codec.CodecUtil;
import dev.leita.codec.IndexOutput;
import dev.leita.codec.ValueCodec;
import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.LeitaIndexException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.MemorySegment;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32;

/**
 * Write-ahead log. Every write is appended here before it touches the in-memory buffer, so a crash
 * loses nothing that was acknowledged. Files are named by generation and never appended to after a
 * restart; a flush rolls to a new generation and deletes the older files.
 *
 * <p>Record: {@code int payloadLength, int crc32(payload), payload}. A torn record at the end of
 * the newest file is a crashed write and is cut off; damage anywhere else is corruption.
 */
public final class Translog implements AutoCloseable {

  private static final String CODEC = "LeitaTranslog";
  private static final int VERSION = 1;
  private static final Pattern FILE = Pattern.compile("translog-(\\d{10})\\.tlog");

  private final Path directory;
  private IndexOutput current;
  private long generation;

  private Translog(final Path directory, final long generation) {
    this.directory = directory;
    this.generation = generation;
    this.current = create(generation);
  }

  /** Opens the log for appending in a new generation, after the existing ones. */
  public static Translog open(final Path directory, final long minimumGeneration) {
    try {
      Files.createDirectories(directory);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot create " + directory, e);
    }
    final List<Long> existing = generations(directory);
    final long last =
        existing.isEmpty() ? minimumGeneration - 1 : existing.get(existing.size() - 1);
    return new Translog(directory, Math.max(last + 1, minimumGeneration));
  }

  private IndexOutput create(final long newGeneration) {
    final IndexOutput out = new IndexOutput(file(directory, newGeneration));
    CodecUtil.writeHeader(out, CODEC, VERSION);
    out.writeLong(newGeneration);
    out.sync();
    return out;
  }

  private static Path file(final Path directory, final long generation) {
    return directory.resolve(String.format("translog-%010d.tlog", generation));
  }

  private static List<Long> generations(final Path directory) {
    final List<Long> result = new ArrayList<>();
    try (Stream<Path> files = Files.list(directory)) {
      files.forEach(
          path -> {
            final Matcher matcher = FILE.matcher(path.getFileName().toString());
            if (matcher.matches()) {
              result.add(Long.parseLong(matcher.group(1)));
            }
          });
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot list " + directory, e);
    }
    result.sort(Long::compare);
    return result;
  }

  public long generation() {
    return generation;
  }

  public void add(final Operation operation) {
    final ByteBlockOutput payload = new ByteBlockOutput();
    payload.writeByte((byte) operation.type().ordinal());
    payload.writeString(operation.id());
    if (operation.type() == Operation.Type.INDEX) {
      ValueCodec.write(payload, operation.source());
    }
    final byte[] bytes = payload.toByteArray();
    final CRC32 crc = new CRC32();
    crc.update(bytes);
    current.writeInt(bytes.length);
    current.writeInt((int) crc.getValue());
    current.writeBytes(bytes);
  }

  /** Makes everything appended so far durable. */
  public void sync() {
    current.sync();
  }

  /** Starts a new generation; operations added from now on are not covered by older files. */
  public long roll() {
    current.sync();
    current.close();
    generation++;
    current = create(generation);
    return generation;
  }

  public void trimBefore(final long keepFrom) {
    for (final long old : generations(directory)) {
      if (old < keepFrom && old != generation) {
        try {
          Files.deleteIfExists(file(directory, old));
        } catch (final IOException e) {
          throw new UncheckedIOException("cannot delete translog generation " + old, e);
        }
      }
    }
  }

  @Override
  public void close() {
    current.sync();
    current.close();
  }

  /** Reads the operations of every generation from the given one, repairing a torn tail. */
  public static List<Operation> recover(final Path directory, final long fromGeneration) {
    if (!Files.isDirectory(directory)) {
      return List.of();
    }
    final List<Long> all = generations(directory);
    final List<Long> wanted = all.stream().filter(g -> g >= fromGeneration).toList();
    final List<Operation> operations = new ArrayList<>();
    for (int i = 0; i < wanted.size(); i++) {
      final boolean newest = wanted.get(i).equals(all.get(all.size() - 1));
      readFile(file(directory, wanted.get(i)), newest, operations);
    }
    return operations;
  }

  private static void readFile(final Path path, final boolean newest, final List<Operation> out) {
    final byte[] bytes;
    try {
      bytes = Files.readAllBytes(path);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot read " + path, e);
    }
    final String name = path.getFileName().toString();
    final MemorySegment segment = MemorySegment.ofArray(bytes);
    long position;
    try {
      position = CodecUtil.checkHeader(segment, name, CODEC, VERSION) + 8;
    } catch (final LeitaCorruptionException | IndexOutOfBoundsException e) {
      if (newest && bytes.length < 64) {
        truncate(path, 0);
        return;
      }
      throw new LeitaCorruptionException("translog " + name + " has a bad header", e);
    }
    while (position < bytes.length) {
      final Record record = readRecord(segment, bytes.length, position);
      if (record.operation() != null) {
        out.add(record.operation());
        position = record.end();
        continue;
      }
      if (newest && record.tornWrite()) {
        truncate(path, position);
        return;
      }
      throw new LeitaCorruptionException(
          "translog " + name + " is corrupted at offset " + position + ": " + record.problem());
    }
  }

  /** Either an operation and where the next record starts, or the damage found. */
  private record Record(Operation operation, long end, String problem, boolean tornWrite) {

    static Record ok(final Operation operation, final long end) {
      return new Record(operation, end, null, false);
    }

    static Record damaged(final String problem, final boolean tornWrite) {
      return new Record(null, -1, problem, tornWrite);
    }
  }

  private static Record readRecord(
      final MemorySegment segment, final long length, final long position) {
    if (position + 8 > length) {
      return Record.damaged("incomplete record header", true);
    }
    final ByteReader in = new ByteReader(segment, position);
    final int payloadLength = in.readInt();
    final int expectedCrc = in.readInt();
    final long end = position + 8L + payloadLength;
    if (payloadLength < 0 || end > length) {
      return Record.damaged("incomplete record body", true);
    }
    final byte[] payload = new byte[payloadLength];
    in.readBytes(payload, 0, payloadLength);
    final CRC32 crc = new CRC32();
    crc.update(payload);
    if ((int) crc.getValue() != expectedCrc) {
      return Record.damaged("checksum mismatch", end == length);
    }
    final ByteReader body = new ByteReader(MemorySegment.ofArray(payload), 0);
    final Operation.Type type = Operation.Type.values()[body.readByte()];
    final String id = body.readString();
    final Operation operation =
        type == Operation.Type.INDEX
            ? Operation.index(id, ValueCodec.decodeDocument(body))
            : Operation.delete(id);
    return Record.ok(operation, end);
  }

  private static void truncate(final Path path, final long size) {
    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
      channel.truncate(size);
      channel.force(true);
    } catch (final IOException e) {
      throw new LeitaIndexException("cannot repair translog " + path, e);
    }
  }
}
