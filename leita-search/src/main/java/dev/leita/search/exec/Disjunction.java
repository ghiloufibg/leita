package dev.leita.search.exec;

/** Min-heap over scorers keyed by their current doc, giving the next doc matched by any of them. */
final class Disjunction {

  private final Scorer[] heap;

  Disjunction(final Scorer[] scorers) {
    this.heap = scorers.clone();
  }

  /** Moves every scorer to at least the target and returns the smallest doc, or NO_MORE_DOCS. */
  int advance(final int target) {
    if (heap.length == 0) {
      return Scorer.NO_MORE_DOCS;
    }
    while (heap[0].docId() < target) {
      heap[0].advance(target);
      siftDown(0);
    }
    return heap[0].docId();
  }

  long cost() {
    long total = 0;
    for (final Scorer scorer : heap) {
      total += scorer.cost();
    }
    return total;
  }

  private void siftDown(final int start) {
    int i = start;
    while (true) {
      final int left = 2 * i + 1;
      if (left >= heap.length) {
        return;
      }
      int smallest = left;
      final int right = left + 1;
      if (right < heap.length && heap[right].docId() < heap[left].docId()) {
        smallest = right;
      }
      if (heap[smallest].docId() >= heap[i].docId()) {
        return;
      }
      final Scorer swap = heap[i];
      heap[i] = heap[smallest];
      heap[smallest] = swap;
      i = smallest;
    }
  }
}
