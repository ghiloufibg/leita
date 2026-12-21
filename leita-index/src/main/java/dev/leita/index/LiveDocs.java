package dev.leita.index;

public interface LiveDocs {

  boolean isLive(int doc);

  int liveCount();

  int maxDoc();

  default boolean hasDeletes() {
    return liveCount() != maxDoc();
  }

  static LiveDocs all(final int maxDoc) {
    return new LiveDocs() {
      @Override
      public boolean isLive(final int doc) {
        return true;
      }

      @Override
      public int liveCount() {
        return maxDoc;
      }

      @Override
      public int maxDoc() {
        return maxDoc;
      }
    };
  }
}
