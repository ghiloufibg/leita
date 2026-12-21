package dev.leita.codec;

import dev.leita.core.LeitaCorruptionException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Read-only memory mapping of an index file, owned by an {@link Arena}. */
public final class MappedFile {

  private MappedFile() {}

  public static MemorySegment map(final Path path, final Arena arena) {
    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
      final long size = channel.size();
      if (size < CodecUtil.FOOTER_LENGTH) {
        throw new LeitaCorruptionException(
            path.getFileName() + " is truncated (" + size + " bytes)");
      }
      return channel.map(FileChannel.MapMode.READ_ONLY, 0, size, arena);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot map " + path, e);
    }
  }

  public static boolean exists(final Path path) {
    return Files.exists(path);
  }
}
