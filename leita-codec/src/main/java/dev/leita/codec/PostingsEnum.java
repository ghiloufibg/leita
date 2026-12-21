package dev.leita.codec;

/** Iterates the documents containing one term, in increasing doc id order. */
public interface PostingsEnum {

  int NO_MORE_DOCS = Integer.MAX_VALUE;

  /** Current doc id: -1 before the first {@link #nextDoc()}, {@link #NO_MORE_DOCS} at the end. */
  int docId();

  int nextDoc();

  /** Moves to the first doc id greater than or equal to the target. */
  int advance(int target);

  int freq();

  /** Next position of the term in the current document; call at most {@link #freq()} times. */
  int nextPosition();

  long cost();

  PostingsEnum EMPTY =
      new PostingsEnum() {
        @Override
        public int docId() {
          return NO_MORE_DOCS;
        }

        @Override
        public int nextDoc() {
          return NO_MORE_DOCS;
        }

        @Override
        public int advance(final int target) {
          return NO_MORE_DOCS;
        }

        @Override
        public int freq() {
          return 0;
        }

        @Override
        public int nextPosition() {
          throw new IllegalStateException("no positions");
        }

        @Override
        public long cost() {
          return 0;
        }
      };
}
