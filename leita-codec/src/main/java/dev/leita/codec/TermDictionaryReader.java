package dev.leita.codec;

import dev.leita.core.LeitaCorruptionException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Reads one field's term dictionary and the postings it points to, straight from mapped files. */
public final class TermDictionaryReader implements Terms {

  private final MemorySegment dictionary;
  private final MemorySegment docs;
  private final MemorySegment positions;
  private final TermDictionaryWriter.FieldDictionary location;
  private final int blockCount;

  /** The positions segment is null for fields indexed without positions. */
  public TermDictionaryReader(
      final MemorySegment dictionary,
      final TermDictionaryWriter.FieldDictionary location,
      final MemorySegment docs,
      final MemorySegment positions) {
    this.dictionary = dictionary;
    this.location = location;
    this.docs = docs;
    this.positions = positions;
    this.blockCount =
        (int)
            ((location.termCount() + TermDictionaryWriter.BLOCK_SIZE - 1)
                / TermDictionaryWriter.BLOCK_SIZE);
  }

  @Override
  public long size() {
    return location.termCount();
  }

  @Override
  public String termAt(final long ord) {
    if (ord < 0 || ord >= location.termCount()) {
      throw new LeitaCorruptionException("term ordinal " + ord + " is out of range");
    }
    final Enum terms = new Enum();
    terms.seekToOrd(ord);
    return terms.term();
  }

  @Override
  public TermsEnum iterator() {
    return new Enum();
  }

  private long blockOffset(final int block) {
    return ByteReader.longAt(dictionary, location.indexStart() + 8L * block);
  }

  private final class Enum implements TermsEnum {

    private final ByteReader reader = new ByteReader(dictionary, location.start());
    private byte[] term = new byte[32];
    private int termLength;
    private long ord = -1;
    private int docFreq;
    private long totalTermFreq;
    private long docFp;
    private long posFp;

    void seekToOrd(final long target) {
      final int block = (int) (target / TermDictionaryWriter.BLOCK_SIZE);
      reader.seek(location.start() + blockOffset(block));
      ord = (long) block * TermDictionaryWriter.BLOCK_SIZE - 1;
      for (long i = ord; i < target; i++) {
        next();
      }
    }

    @Override
    public boolean next() {
      if (ord + 1 >= location.termCount()) {
        ord = location.termCount();
        return false;
      }
      if (ord == -1) {
        reader.seek(location.start());
      }
      ord++;
      if (ord % TermDictionaryWriter.BLOCK_SIZE == 0) {
        termLength = reader.readVInt();
        ensureCapacity(termLength);
        reader.readBytes(term, 0, termLength);
        docFreq = reader.readVInt();
        totalTermFreq = docFreq + reader.readVLong();
        docFp = reader.readVLong();
        posFp = reader.readVLong() - 1;
      } else {
        final int prefix = reader.readVInt();
        final int suffix = reader.readVInt();
        ensureCapacity(prefix + suffix);
        reader.readBytes(term, prefix, suffix);
        termLength = prefix + suffix;
        docFreq = reader.readVInt();
        totalTermFreq = docFreq + reader.readVLong();
        docFp += reader.readVLong();
        posFp += reader.readVLong();
      }
      return true;
    }

    private void ensureCapacity(final int length) {
      if (length > term.length) {
        term = Arrays.copyOf(term, Math.max(length, term.length * 2));
      }
    }

    @Override
    public SeekStatus seekCeil(final String text) {
      if (location.termCount() == 0) {
        return SeekStatus.END;
      }
      final byte[] target = text.getBytes(StandardCharsets.UTF_8);
      int low = 0;
      int high = blockCount - 1;
      int candidate = -1;
      while (low <= high) {
        final int mid = (low + high) >>> 1;
        if (compareFirstTerm(mid, target) <= 0) {
          candidate = mid;
          low = mid + 1;
        } else {
          high = mid - 1;
        }
      }
      if (candidate < 0) {
        ord = -1;
      } else {
        reader.seek(location.start() + blockOffset(candidate));
        ord = (long) candidate * TermDictionaryWriter.BLOCK_SIZE - 1;
      }
      while (next()) {
        final int cmp = compareCurrent(target);
        if (cmp >= 0) {
          return cmp == 0 ? SeekStatus.FOUND : SeekStatus.NOT_FOUND;
        }
      }
      return SeekStatus.END;
    }

    private int compareFirstTerm(final int block, final byte[] target) {
      final ByteReader first = new ByteReader(dictionary, location.start() + blockOffset(block));
      final int length = first.readVInt();
      final long base = first.position();
      final int common = Math.min(length, target.length);
      for (int i = 0; i < common; i++) {
        final int cmp =
            (dictionary.get(ValueLayout.JAVA_BYTE, base + i) & 0xFF) - (target[i] & 0xFF);
        if (cmp != 0) {
          return cmp;
        }
      }
      return length - target.length;
    }

    private int compareCurrent(final byte[] target) {
      final int common = Math.min(termLength, target.length);
      for (int i = 0; i < common; i++) {
        final int cmp = (term[i] & 0xFF) - (target[i] & 0xFF);
        if (cmp != 0) {
          return cmp;
        }
      }
      return termLength - target.length;
    }

    @Override
    public String term() {
      return new String(term, 0, termLength, StandardCharsets.UTF_8);
    }

    @Override
    public int docFreq() {
      return docFreq;
    }

    @Override
    public long totalTermFreq() {
      return totalTermFreq;
    }

    @Override
    public PostingsEnum postings(final boolean withPositions) {
      return new PostingsReader(
          docs, docFp, docFreq, withPositions && positions != null ? positions : null, posFp);
    }
  }
}
