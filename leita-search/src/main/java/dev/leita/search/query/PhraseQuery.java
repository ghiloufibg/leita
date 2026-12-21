package dev.leita.search.query;

/** Exact phrase: the analyzed terms must appear at consecutive positions. */
public record PhraseQuery(String field, String text) implements Query {}
