package dev.leita.search.query;

public record TermQuery(String field, Object value) implements Query {}
