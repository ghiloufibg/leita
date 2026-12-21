package dev.leita.codec;

import dev.leita.core.LeitaIndexException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;

/** Buffered, checksummed writer of one index file. */
public final class IndexOutput implements DataOutput, AutoCloseable {

  private static final int BUFFER_SIZE = 64 * 1024;

  private final Path path;
  private final FileChannel channel;
  private final byte[] buffer = new byte[BUFFER_SIZE];
  private final CRC32 crc = new CRC32();
  private int buffered;
  private long written;
  private boolean closed;

  public IndexOutput(final Path path) {
    this.path = path;
    try {
      this.channel =
          FileChannel.open(
              path,
              StandardOpenOption.CREATE,
              StandardOpenOption.WRITE,
              StandardOpenOption.TRUNCATE_EXISTING);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot create " + path, e);
    }
  }

  public Path path() {
    return path;
  }

  @Override
  public void writeByte(final byte value) {
    if (buffered == BUFFER_SIZE) {
      flushBuffer();
    }
    buffer[buffered++] = value;
  }

  @Override
  public void writeBytes(final byte[] bytes, final int offset, final int length) {
    if (length >= BUFFER_SIZE) {
      flushBuffer();
      crc.update(bytes, offset, length);
      writeFully(ByteBuffer.wrap(bytes, offset, length));
      written += length;
      return;
    }
    if (length > BUFFER_SIZE - buffered) {
      flushBuffer();
    }
    System.arraycopy(bytes, offset, buffer, buffered, length);
    buffered += length;
  }

  @Override
  public long getFilePointer() {
    return written + buffered;
  }

  /** CRC-32 of everything written so far. */
  public long checksum() {
    flushBuffer();
    return crc.getValue();
  }

  private void flushBuffer() {
    if (buffered == 0) {
      return;
    }
    crc.update(buffer, 0, buffered);
    writeFully(ByteBuffer.wrap(buffer, 0, buffered));
    written += buffered;
    buffered = 0;
  }

  private void writeFully(final ByteBuffer data) {
    try {
      while (data.hasRemaining()) {
        channel.write(data);
      }
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot write " + path, e);
    }
  }

  /** Forces the file content to stable storage. */
  public void sync() {
    flushBuffer();
    try {
      channel.force(true);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot sync " + path, e);
    }
  }

  @Override
  public void close() {
    if (closed) {
      return;
    }
    closed = true;
    try {
      flushBuffer();
      channel.close();
    } catch (final IOException e) {
      throw new LeitaIndexException("cannot close " + path, e);
    }
  }
}
