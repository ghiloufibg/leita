package dev.leita.engine;

public record IndexStats(
    String name,
    long documents,
    long deletedDocuments,
    long bufferedDocuments,
    int segments,
    long sizeBytes,
    long commitGeneration) {}
