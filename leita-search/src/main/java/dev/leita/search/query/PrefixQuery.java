package dev.leita.search.query;

public record PrefixQuery(String field, String prefix) implements Query {}
