package dev.leita.codec;

import dev.leita.core.LeitaCorruptionException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * The live-docs bitset of a segment: {@code maxDoc}, then 8-byte words with a bit set per live doc.
 */
public final class LiveDocsFormat {

  private static final String CODEC = "LeitaLiveDocs";
  private static final int VERSION = 1;

  private LiveDocsFormat() {}

  public record Bits(int maxDoc, long[] words) {}

  public static void write(final Path path, final int maxDoc, final long[] words) {
    try (IndexOutput out = new IndexOutput(path)) {
      CodecUtil.writeHeader(out, CODEC, VERSION);
      out.writeInt(maxDoc);
      out.writeVInt(words.length);
      for (final long word : words) {
        out.writeLong(word);
      }
      CodecUtil.writeFooter(out);
      out.sync();
    }
  }

  public static Bits read(final Path path) {
    try (Arena arena = Arena.ofConfined();
        FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
      final MemorySegment file =
          channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size(), arena);
      final String name = path.getFileName().toString();
      CodecUtil.verifyChecksum(file, name);
      final ByteReader in = new ByteReader(file, CodecUtil.checkHeader(file, name, CODEC, VERSION));
      final int maxDoc = in.readInt();
      final long[] words = new long[in.readVInt()];
      if (words.length != (maxDoc + 63) >>> 6) {
        throw new LeitaCorruptionException(name + " has an inconsistent word count");
      }
      for (int i = 0; i < words.length; i++) {
        words[i] = in.readLong();
      }
      return new Bits(maxDoc, words);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot read " + path, e);
    }
  }
}
