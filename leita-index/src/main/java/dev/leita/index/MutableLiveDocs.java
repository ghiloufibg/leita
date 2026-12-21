package dev.leita.index;

import java.util.Arrays;

/** Live-docs bitset owned by a single writer; readers get immutable {@link #snapshot()} copies. */
public final class MutableLiveDocs implements LiveDocs {

  private final long[] words;
  private final int maxDoc;
  private int liveCount;

  public MutableLiveDocs(final int maxDoc) {
    this.maxDoc = maxDoc;
    this.words = new long[(maxDoc + 63) >>> 6];
    Arrays.fill(words, -1L);
    this.liveCount = maxDoc;
  }

  private MutableLiveDocs(final long[] words, final int maxDoc) {
    this.words = words;
    this.maxDoc = maxDoc;
    int live = 0;
    for (final long word : words) {
      live += Long.bitCount(word);
    }
    this.liveCount = live - (words.length * 64 - maxDoc);
  }

  public static MutableLiveDocs fromWords(final long[] words, final int maxDoc) {
    final long[] copy = Arrays.copyOf(words, (maxDoc + 63) >>> 6);
    final int tail = copy.length * 64 - maxDoc;
    if (tail > 0 && copy.length > 0) {
      copy[copy.length - 1] |= -1L << (64 - tail);
    }
    return new MutableLiveDocs(copy, maxDoc);
  }

  /** Marks the document deleted, returning true when it was live before. */
  public boolean delete(final int doc) {
    final long mask = 1L << doc;
    final int word = doc >>> 6;
    if ((words[word] & mask) == 0) {
      return false;
    }
    words[word] &= ~mask;
    liveCount--;
    return true;
  }

  @Override
  public boolean isLive(final int doc) {
    return (words[doc >>> 6] & (1L << doc)) != 0;
  }

  @Override
  public int liveCount() {
    return liveCount;
  }

  @Override
  public int maxDoc() {
    return maxDoc;
  }

  public long[] words() {
    return Arrays.copyOf(words, words.length);
  }

  public LiveDocs snapshot() {
    if (liveCount == maxDoc) {
      return LiveDocs.all(maxDoc);
    }
    final long[] copy = Arrays.copyOf(words, words.length);
    final int count = liveCount;
    return new LiveDocs() {
      @Override
      public boolean isLive(final int doc) {
        return (copy[doc >>> 6] & (1L << doc)) != 0;
      }

      @Override
      public int liveCount() {
        return count;
      }

      @Override
      public int maxDoc() {
        return maxDoc;
      }
    };
  }
}
