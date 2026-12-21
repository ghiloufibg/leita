package dev.leita.search.query;

public sealed interface Query
    permits MatchAllQuery,
        TermQuery,
        TermsQuery,
        MatchQuery,
        PhraseQuery,
        RangeQuery,
        PrefixQuery,
        FuzzyQuery,
        ExistsQuery,
        BoolQuery,
        ConstantScoreQuery {}
