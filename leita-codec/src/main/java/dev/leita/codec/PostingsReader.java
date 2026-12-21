package dev.leita.codec;

import java.lang.foreign.MemorySegment;

/** Decodes the postings of one term written by {@link PostingsWriter}, skipping whole blocks. */
public final class PostingsReader implements PostingsEnum {

  private final MemorySegment docs;
  private final MemorySegment positions;
  private final int docFreq;
  private final int numBlocks;
  private final int tailCount;
  private final ByteReader skipReader;
  private final ByteReader posReader;

  private int nextBlock;
  private long nextBlockFp;
  private long nextBlockPosFp;
  private int lastDocOfConsumedBlocks = -1;
  private int pendingLastDoc;
  private int pendingBlockSize;
  private int pendingPosSize;
  private boolean tailLoaded;

  private final int[] docBuffer = new int[BitPacking.BLOCK_SIZE];
  private final int[] freqBuffer = new int[BitPacking.BLOCK_SIZE];
  private int bufferCount;
  private int bufferIndex = -1;
  private int doc = -1;

  private long positionPointer;
  private int positionsRemaining;
  private int lastPosition;

  /** Pass a null positions segment when positions are not needed. */
  public PostingsReader(
      final MemorySegment docs,
      final long docFp,
      final int docFreq,
      final MemorySegment positions,
      final long posFp) {
    this.docs = docs;
    this.positions = positions;
    this.docFreq = docFreq;
    final ByteReader header = new ByteReader(docs, docFp);
    this.numBlocks = header.readVInt();
    final int skipBytes = header.readVInt();
    this.skipReader = new ByteReader(docs, header.position());
    this.nextBlockFp = header.position() + skipBytes;
    this.nextBlockPosFp = posFp;
    this.tailCount = docFreq - numBlocks * BitPacking.BLOCK_SIZE;
    this.posReader = positions == null ? null : new ByteReader(positions, posFp);
  }

  @Override
  public int docId() {
    return doc;
  }

  @Override
  public int nextDoc() {
    if (doc == NO_MORE_DOCS) {
      return NO_MORE_DOCS;
    }
    skipUnreadPositions();
    bufferIndex++;
    if (bufferIndex >= bufferCount) {
      if (!loadNextBuffer()) {
        return doc = NO_MORE_DOCS;
      }
      bufferIndex = 0;
    }
    doc = docBuffer[bufferIndex];
    positionsRemaining = positions == null ? 0 : freqBuffer[bufferIndex];
    lastPosition = 0;
    return doc;
  }

  @Override
  public int advance(final int target) {
    if (doc >= target) {
      return doc;
    }
    if (bufferCount == 0 || docBuffer[bufferCount - 1] < target) {
      if (!seekBuffer(target)) {
        return doc = NO_MORE_DOCS;
      }
    }
    int current = nextDoc();
    while (current < target) {
      current = nextDoc();
    }
    return current;
  }

  @Override
  public int freq() {
    return freqBuffer[bufferIndex];
  }

  @Override
  public int nextPosition() {
    if (positions == null || positionsRemaining == 0) {
      throw new IllegalStateException("no position available");
    }
    posReader.seek(positionPointer);
    lastPosition += posReader.readVInt();
    positionPointer = posReader.position();
    positionsRemaining--;
    return lastPosition;
  }

  @Override
  public long cost() {
    return docFreq;
  }

  private void skipUnreadPositions() {
    if (positionsRemaining > 0) {
      posReader.seek(positionPointer);
      for (int i = 0; i < positionsRemaining; i++) {
        posReader.skipVInt();
      }
      positionPointer = posReader.position();
      positionsRemaining = 0;
    }
  }

  private boolean loadNextBuffer() {
    if (nextBlock < numBlocks) {
      readSkipEntry();
      decodeBlock();
      return true;
    }
    if (!tailLoaded && tailCount > 0) {
      decodeTail();
      return true;
    }
    return false;
  }

  // Loads the first buffer whose last doc reaches the target, jumping over earlier blocks
  // undecoded.
  private boolean seekBuffer(final int target) {
    while (nextBlock < numBlocks) {
      readSkipEntry();
      if (pendingLastDoc >= target) {
        decodeBlock();
        positionsRemaining = 0;
        return true;
      }
      nextBlockFp += pendingBlockSize;
      nextBlockPosFp += pendingPosSize;
      lastDocOfConsumedBlocks = pendingLastDoc;
      nextBlock++;
    }
    if (!tailLoaded && tailCount > 0) {
      decodeTail();
      positionsRemaining = 0;
      return docBuffer[bufferCount - 1] >= target;
    }
    return false;
  }

  private void readSkipEntry() {
    pendingLastDoc = lastDocOfConsumedBlocks + skipReader.readVInt();
    pendingBlockSize = skipReader.readVInt();
    pendingPosSize = skipReader.readVInt();
  }

  private void decodeBlock() {
    final long afterGaps = BitPacking.unpack(docs, nextBlockFp, docBuffer);
    BitPacking.unpack(docs, afterGaps, freqBuffer);
    int running = lastDocOfConsumedBlocks;
    for (int i = 0; i < BitPacking.BLOCK_SIZE; i++) {
      running += docBuffer[i] + 1;
      docBuffer[i] = running;
      freqBuffer[i]++;
    }
    bufferCount = BitPacking.BLOCK_SIZE;
    bufferIndex = -1;
    positionPointer = nextBlockPosFp;
    nextBlockFp += pendingBlockSize;
    nextBlockPosFp += pendingPosSize;
    lastDocOfConsumedBlocks = pendingLastDoc;
    nextBlock++;
  }

  private void decodeTail() {
    final ByteReader reader = new ByteReader(docs, nextBlockFp);
    int running = lastDocOfConsumedBlocks;
    for (int i = 0; i < tailCount; i++) {
      running += reader.readVInt() + 1;
      docBuffer[i] = running;
      freqBuffer[i] = reader.readVInt() + 1;
    }
    bufferCount = tailCount;
    bufferIndex = -1;
    positionPointer = nextBlockPosFp;
    tailLoaded = true;
  }
}
