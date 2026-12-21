package dev.leita.codec;

/**
 * Writes the postings of one term at a time.
 *
 * <p>Docs file, per term: {@code vint numBlocks, vint skipBytes, skip table, blocks, tail}.
 *
 * <ul>
 *   <li>Doc ids are stored as gaps: {@code doc - previousDoc - 1}, starting from -1.
 *   <li>Every 128 docs form a block: the 128 gaps then the 128 values of {@code freq - 1}, each
 *       bit-packed ({@link BitPacking}). The remaining docs (fewer than 128) form the tail, two
 *       vints per doc.
 *   <li>The skip table has one entry per block: {@code vint lastDocGap} (last doc of the block
 *       minus the last doc of the previous block), {@code vint blockBytes}, {@code vint posBytes}
 *       (bytes the block's docs take in the positions file). A reader can jump over a block without
 *       decoding it by adding these sizes to its file offsets.
 * </ul>
 *
 * <p>Positions file, per term: for each doc, {@code freq} vints, the first position then gaps.
 */
public final class PostingsWriter {

  private final IndexOutput docOut;
  private final IndexOutput posOut;

  private final int[] gaps = new int[BitPacking.BLOCK_SIZE];
  private final int[] freqs = new int[BitPacking.BLOCK_SIZE];
  private final ByteBlockOutput blocks = new ByteBlockOutput();
  private final IntArrayList lastDocGaps = new IntArrayList();
  private final IntArrayList blockSizes = new IntArrayList();
  private final IntArrayList posSizes = new IntArrayList();

  private int buffered;
  private int docFreq;
  private long totalTermFreq;
  private int lastDoc;
  private int lastBlockLastDoc;
  private int lastPosition;
  private long termPosStart;
  private long blockPosStart;

  /** The positions output is null for fields without positions. */
  public PostingsWriter(final IndexOutput docOut, final IndexOutput posOut) {
    this.docOut = docOut;
    this.posOut = posOut;
  }

  public void startTerm() {
    buffered = 0;
    docFreq = 0;
    totalTermFreq = 0;
    lastDoc = -1;
    lastBlockLastDoc = -1;
    blocks.reset();
    lastDocGaps.clear();
    blockSizes.clear();
    posSizes.clear();
    termPosStart = posOut == null ? -1 : posOut.getFilePointer();
    blockPosStart = termPosStart;
  }

  public void addDoc(final int doc, final int freq) {
    if (doc <= lastDoc || freq < 1) {
      throw new IllegalArgumentException("docs must increase and freq must be positive");
    }
    if (buffered == BitPacking.BLOCK_SIZE) {
      flushBlock();
    }
    gaps[buffered] = doc - lastDoc - 1;
    freqs[buffered] = freq - 1;
    buffered++;
    lastDoc = doc;
    docFreq++;
    totalTermFreq += freq;
    lastPosition = 0;
  }

  /** Adds the next position of the current doc; call it once per occurrence, in order. */
  public void addPosition(final int position) {
    posOut.writeVInt(position - lastPosition);
    lastPosition = position;
  }

  private void flushBlock() {
    final long start = blocks.getFilePointer();
    BitPacking.pack(gaps, blocks);
    BitPacking.pack(freqs, blocks);
    lastDocGaps.add(lastDoc - lastBlockLastDoc);
    blockSizes.add((int) (blocks.getFilePointer() - start));
    if (posOut == null) {
      posSizes.add(0);
    } else {
      final long posNow = posOut.getFilePointer();
      posSizes.add((int) (posNow - blockPosStart));
      blockPosStart = posNow;
    }
    lastBlockLastDoc = lastDoc;
    buffered = 0;
  }

  public TermMeta finishTerm() {
    if (buffered == BitPacking.BLOCK_SIZE) {
      flushBlock();
    }
    final long docFp = docOut.getFilePointer();
    final ByteBlockOutput skip = new ByteBlockOutput();
    for (int b = 0; b < lastDocGaps.size(); b++) {
      skip.writeVInt(lastDocGaps.get(b));
      skip.writeVInt(blockSizes.get(b));
      skip.writeVInt(posSizes.get(b));
    }
    docOut.writeVInt(lastDocGaps.size());
    docOut.writeVInt((int) skip.getFilePointer());
    skip.writeTo(docOut);
    blocks.writeTo(docOut);
    for (int i = 0; i < buffered; i++) {
      docOut.writeVInt(gaps[i]);
      docOut.writeVInt(freqs[i]);
    }
    return new TermMeta(docFreq, totalTermFreq, docFp, termPosStart);
  }
}
