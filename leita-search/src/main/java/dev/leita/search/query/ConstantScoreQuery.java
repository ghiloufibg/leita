package dev.leita.search.query;

public record ConstantScoreQuery(Query filter, double score) implements Query {}
