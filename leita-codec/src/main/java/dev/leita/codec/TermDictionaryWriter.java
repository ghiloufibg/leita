package dev.leita.codec;

import java.nio.charset.StandardCharsets;

/**
 * Writes the sorted terms of a field in blocks of {@value #BLOCK_SIZE}. The first term of a block
 * is stored whole with absolute file offsets; the others store a shared prefix length, the suffix
 * and offsets as differences from the previous term. After the blocks come the block offsets, 8
 * bytes each, which readers binary search to find the block that may hold a term.
 */
public final class TermDictionaryWriter {

  public static final int BLOCK_SIZE = 16;

  /** Location of one field's dictionary inside the file. */
  public record FieldDictionary(long start, long termCount, long indexStart) {}

  private final IndexOutput out;
  private final LongArrayList blockOffsets = new LongArrayList();
  private long fieldStart;
  private long termCount;
  private int inBlock;
  private byte[] previousTerm;
  private TermMeta previousMeta;

  public TermDictionaryWriter(final IndexOutput out) {
    this.out = out;
  }

  public void startField() {
    fieldStart = out.getFilePointer();
    blockOffsets.clear();
    termCount = 0;
    inBlock = 0;
    previousTerm = null;
    previousMeta = null;
  }

  /** Terms must arrive in strictly increasing code point order. */
  public void addTerm(final String term, final TermMeta meta) {
    final byte[] bytes = term.getBytes(StandardCharsets.UTF_8);
    if (previousTerm != null && compareBytes(previousTerm, bytes) >= 0) {
      throw new IllegalArgumentException("terms must be added in increasing order: " + term);
    }
    if (inBlock == 0) {
      blockOffsets.add(out.getFilePointer() - fieldStart);
      out.writeVInt(bytes.length);
      out.writeBytes(bytes, 0, bytes.length);
      out.writeVInt(meta.docFreq());
      out.writeVLong(meta.totalTermFreq() - meta.docFreq());
      out.writeVLong(meta.docFp());
      out.writeVLong(meta.posFp() + 1);
    } else {
      final int prefix = commonPrefix(previousTerm, bytes);
      out.writeVInt(prefix);
      out.writeVInt(bytes.length - prefix);
      out.writeBytes(bytes, prefix, bytes.length - prefix);
      out.writeVInt(meta.docFreq());
      out.writeVLong(meta.totalTermFreq() - meta.docFreq());
      out.writeVLong(meta.docFp() - previousMeta.docFp());
      out.writeVLong(meta.posFp() - previousMeta.posFp());
    }
    previousTerm = bytes;
    previousMeta = meta;
    termCount++;
    inBlock = (inBlock + 1) % BLOCK_SIZE;
  }

  public FieldDictionary finishField() {
    final long indexStart = out.getFilePointer();
    for (int i = 0; i < blockOffsets.size(); i++) {
      out.writeLong(blockOffsets.get(i));
    }
    return new FieldDictionary(fieldStart, termCount, indexStart);
  }

  static int compareBytes(final byte[] a, final byte[] b) {
    final int length = Math.min(a.length, b.length);
    for (int i = 0; i < length; i++) {
      final int cmp = (a[i] & 0xFF) - (b[i] & 0xFF);
      if (cmp != 0) {
        return cmp;
      }
    }
    return a.length - b.length;
  }

  private static int commonPrefix(final byte[] a, final byte[] b) {
    final int length = Math.min(a.length, b.length);
    int i = 0;
    while (i < length && a[i] == b[i]) {
      i++;
    }
    return i;
  }
}
