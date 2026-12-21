package dev.leita.codec;

/**
 * Where the postings of one term live: counts, and start offsets in the docs and positions files.
 */
public record TermMeta(int docFreq, long totalTermFreq, long docFp, long posFp) {}
