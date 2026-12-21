package dev.leita.search.exec;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.codec.NumericDocValues;
import dev.leita.codec.PostingsEnum;
import dev.leita.codec.TermsEnum;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.FieldValues;
import dev.leita.core.LeitaQueryException;
import dev.leita.core.TermOrder;
import dev.leita.index.FieldReader;
import dev.leita.index.SegmentReader;
import dev.leita.search.query.BoolQuery;
import dev.leita.search.query.ConstantScoreQuery;
import dev.leita.search.query.ExistsQuery;
import dev.leita.search.query.FuzzyQuery;
import dev.leita.search.query.MatchAllQuery;
import dev.leita.search.query.MatchQuery;
import dev.leita.search.query.PhraseQuery;
import dev.leita.search.query.PrefixQuery;
import dev.leita.search.query.Query;
import dev.leita.search.query.RangeQuery;
import dev.leita.search.query.TermQuery;
import dev.leita.search.query.TermsQuery;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** Binds a query tree to the statistics of a searcher, producing a {@link Weight}. */
public final class QueryPlanner {

  private static final Weight NO_MATCH = reader -> null;

  private final IndexSearcher searcher;

  private QueryPlanner(final IndexSearcher searcher) {
    this.searcher = searcher;
  }

  public static Weight plan(final Query query, final IndexSearcher searcher) {
    return new QueryPlanner(searcher).create(query);
  }

  private Weight create(final Query query) {
    return switch (query) {
      case MatchAllQuery q -> matchAll();
      case TermQuery q -> term(q.field(), q.value());
      case TermsQuery q -> terms(q);
      case MatchQuery q -> match(q);
      case PhraseQuery q -> phrase(q);
      case RangeQuery q -> range(q);
      case PrefixQuery q -> prefix(q);
      case FuzzyQuery q -> fuzzy(q);
      case ExistsQuery q -> exists(q);
      case BoolQuery q -> bool(q);
      case ConstantScoreQuery q -> constantScore(create(q.filter()), q.score());
    };
  }

  private static Weight matchAll() {
    return reader -> new PredicateScorer(reader.maxDoc(), doc -> true, 1.0);
  }

  private static Weight constantScore(final Weight inner, final double score) {
    return reader -> {
      final Scorer scorer = inner.scorer(reader);
      return scorer == null ? null : new ConstantScorer(scorer, score);
    };
  }

  private FieldMapping mapped(final String field) {
    return searcher.mapping().get(field);
  }

  private Weight term(final String field, final Object value) {
    final FieldMapping mapping = mapped(field);
    if (mapping == null) {
      return NO_MATCH;
    }
    try {
      if (mapping.type().hasPostings()) {
        return bm25Term(mapping, FieldValues.toKeyword(value));
      }
      final long encoded = FieldValues.encodeNumeric(mapping.type(), value);
      return numericRange(field, encoded, encoded);
    } catch (final IllegalArgumentException e) {
      throw new LeitaQueryException(
          "cannot query field ["
              + field
              + "] of type ["
              + mapping.type().externalName()
              + "]: "
              + e.getMessage(),
          e);
    }
  }

  private Weight bm25Term(final FieldMapping mapping, final String term) {
    final String field = mapping.name();
    final long docFreq = searcher.docFreq(field, term);
    if (docFreq == 0) {
      return NO_MATCH;
    }
    final IndexSearcher.FieldStats stats = searcher.fieldStats(field);
    final double idf = Bm25.idf(stats.docCount(), docFreq);
    final double avgLength = averageLength(stats);
    return reader -> {
      final FieldReader fieldReader = reader.field(field);
      if (fieldReader == null) {
        return null;
      }
      final TermsEnum terms = fieldReader.terms().iterator();
      if (!terms.seekExact(term)) {
        return null;
      }
      return new TermScorer(terms.postings(false), fieldReader.norms(), idf, avgLength);
    };
  }

  private static double averageLength(final IndexSearcher.FieldStats stats) {
    return stats.docCount() == 0 ? 0 : (double) stats.sumLength() / stats.docCount();
  }

  private Weight terms(final TermsQuery query) {
    if (query.values().isEmpty()) {
      return NO_MATCH;
    }
    final List<Weight> clauses = new ArrayList<>();
    for (final Object value : query.values()) {
      clauses.add(term(query.field(), value));
    }
    return constantScore(new BoolWeight(List.of(), clauses, List.of(), List.of(), 1), 1.0);
  }

  private Weight match(final MatchQuery query) {
    final FieldMapping mapping = mapped(query.field());
    if (mapping == null) {
      return NO_MATCH;
    }
    if (mapping.type() != FieldType.TEXT) {
      return term(query.field(), query.text());
    }
    final List<Token> tokens = AnalyzerRegistry.get(mapping.analyzer()).analyze(query.text());
    if (tokens.isEmpty()) {
      return NO_MATCH;
    }
    final List<Weight> clauses = new ArrayList<>();
    for (final Token token : tokens) {
      clauses.add(bm25Term(mapping, token.term()));
    }
    if (query.operator() == MatchQuery.Operator.AND) {
      return new BoolWeight(clauses, List.of(), List.of(), List.of(), 0);
    }
    return new BoolWeight(List.of(), clauses, List.of(), List.of(), 1);
  }

  private Weight phrase(final PhraseQuery query) {
    final FieldMapping mapping = mapped(query.field());
    if (mapping == null) {
      return NO_MATCH;
    }
    if (mapping.type() != FieldType.TEXT) {
      return term(query.field(), query.text());
    }
    final List<Token> tokens = AnalyzerRegistry.get(mapping.analyzer()).analyze(query.text());
    if (tokens.isEmpty()) {
      return NO_MATCH;
    }
    if (tokens.size() == 1) {
      return bm25Term(mapping, tokens.get(0).term());
    }
    final String field = mapping.name();
    final IndexSearcher.FieldStats stats = searcher.fieldStats(field);
    final String[] terms = new String[tokens.size()];
    final int[] offsets = new int[tokens.size()];
    double idf = 0;
    for (int i = 0; i < terms.length; i++) {
      terms[i] = tokens.get(i).term();
      offsets[i] = tokens.get(i).position() - tokens.get(0).position();
      final long docFreq = searcher.docFreq(field, terms[i]);
      if (docFreq == 0) {
        return NO_MATCH;
      }
      idf += Bm25.idf(stats.docCount(), docFreq);
    }
    final double phraseIdf = idf;
    final double avgLength = averageLength(stats);
    return reader -> {
      final FieldReader fieldReader = reader.field(field);
      if (fieldReader == null) {
        return null;
      }
      final PostingsEnum[] enums = new PostingsEnum[terms.length];
      for (int i = 0; i < terms.length; i++) {
        final TermsEnum termsEnum = fieldReader.terms().iterator();
        if (!termsEnum.seekExact(terms[i])) {
          return null;
        }
        enums[i] = termsEnum.postings(true);
      }
      return new PhraseScorer(enums, offsets, fieldReader.norms(), phraseIdf, avgLength);
    };
  }

  private Weight range(final RangeQuery query) {
    final FieldMapping mapping = mapped(query.field());
    if (mapping == null) {
      return NO_MATCH;
    }
    if (mapping.type() == FieldType.TEXT) {
      throw new LeitaQueryException(
          "range query is not supported on text field ["
              + query.field()
              + "], use a keyword field");
    }
    if (mapping.type() == FieldType.KEYWORD) {
      return keywordRange(mapping, query);
    }
    try {
      final long[] bounds = NumericBounds.resolve(mapping.type(), query.lower(), query.upper());
      return bounds == null ? NO_MATCH : numericRange(query.field(), bounds[0], bounds[1]);
    } catch (final IllegalArgumentException e) {
      throw new LeitaQueryException(
          "invalid range on field [" + query.field() + "]: " + e.getMessage(), e);
    }
  }

  private Weight keywordRange(final FieldMapping mapping, final RangeQuery query) {
    final String lower =
        query.lower() == null ? null : FieldValues.toKeyword(query.lower().value());
    final String upper =
        query.upper() == null ? null : FieldValues.toKeyword(query.upper().value());
    final boolean lowerInclusive = query.lower() == null || query.lower().inclusive();
    final boolean upperInclusive = query.upper() == null || query.upper().inclusive();
    return termExpansion(
        mapping.name(),
        lower == null ? "" : lower,
        term -> {
          if (lower != null) {
            final int cmp = TermOrder.compare(term, lower);
            if (cmp < 0 || (cmp == 0 && !lowerInclusive)) {
              return Expansion.SKIP;
            }
          }
          if (upper != null) {
            final int cmp = TermOrder.compare(term, upper);
            if (cmp > 0 || (cmp == 0 && !upperInclusive)) {
              return Expansion.STOP;
            }
          }
          return Expansion.ACCEPT;
        });
  }

  private Weight prefix(final PrefixQuery query) {
    final FieldMapping mapping = mapped(query.field());
    if (mapping == null) {
      return NO_MATCH;
    }
    requirePostings(mapping, "prefix");
    return termExpansion(
        mapping.name(),
        query.prefix(),
        term -> term.startsWith(query.prefix()) ? Expansion.ACCEPT : Expansion.STOP);
  }

  private Weight fuzzy(final FuzzyQuery query) {
    final FieldMapping mapping = mapped(query.field());
    if (mapping == null) {
      return NO_MATCH;
    }
    requirePostings(mapping, "fuzzy");
    final int maxEdits = query.resolvedMaxEdits();
    return termExpansion(
        mapping.name(),
        "",
        term ->
            EditDistance.within(term, query.value(), maxEdits) ? Expansion.ACCEPT : Expansion.SKIP);
  }

  private static void requirePostings(final FieldMapping mapping, final String queryType) {
    if (!mapping.type().hasPostings()) {
      throw new LeitaQueryException(
          queryType
              + " query is not supported on "
              + mapping.type().externalName()
              + " field ["
              + mapping.name()
              + "]");
    }
  }

  private enum Expansion {
    ACCEPT,
    SKIP,
    STOP
  }

  private interface TermFilter {
    Expansion test(String term);
  }

  /** Matches documents containing any dictionary term accepted by the filter; scores 1. */
  private static Weight termExpansion(
      final String field, final String start, final TermFilter filter) {
    return reader -> {
      final FieldReader fieldReader = reader.field(field);
      if (fieldReader == null) {
        return null;
      }
      final TermsEnum terms = fieldReader.terms().iterator();
      final BitSet docs = new BitSet(reader.maxDoc());
      boolean positioned = terms.seekCeil(start) != TermsEnum.SeekStatus.END;
      boolean found = false;
      while (positioned) {
        final Expansion decision = filter.test(terms.term());
        if (decision == Expansion.STOP) {
          break;
        }
        if (decision == Expansion.ACCEPT) {
          final PostingsEnum postings = terms.postings(false);
          for (int doc = postings.nextDoc();
              doc != PostingsEnum.NO_MORE_DOCS;
              doc = postings.nextDoc()) {
            docs.set(doc);
          }
          found = true;
        }
        positioned = terms.next();
      }
      return found ? new PredicateScorer(reader.maxDoc(), docs::get, 1.0) : null;
    };
  }

  private static Weight numericRange(final String field, final long min, final long max) {
    return reader -> {
      final FieldReader fieldReader = reader.field(field);
      if (fieldReader == null) {
        return null;
      }
      final NumericDocValues values = fieldReader.numericValues();
      return new PredicateScorer(
          reader.maxDoc(),
          doc -> {
            final int count = values.count(doc);
            for (int i = 0; i < count; i++) {
              final long value = values.value(doc, i);
              if (value >= min && value <= max) {
                return true;
              }
            }
            return false;
          },
          1.0);
    };
  }

  private Weight exists(final ExistsQuery query) {
    final FieldMapping mapping = mapped(query.field());
    if (mapping == null) {
      return NO_MATCH;
    }
    final String field = mapping.name();
    return reader -> {
      final FieldReader fieldReader = reader.field(field);
      if (fieldReader == null) {
        return null;
      }
      return new PredicateScorer(reader.maxDoc(), hasValue(fieldReader), 1.0);
    };
  }

  private static java.util.function.IntPredicate hasValue(final FieldReader fieldReader) {
    return switch (fieldReader.mapping().type()) {
      case TEXT -> doc -> fieldReader.norms().length(doc) > 0;
      case KEYWORD -> doc -> fieldReader.sortedValues().count(doc) > 0;
      default -> doc -> fieldReader.numericValues().count(doc) > 0;
    };
  }

  private Weight bool(final BoolQuery query) {
    final List<Weight> must = new ArrayList<>();
    for (final Query clause : query.must()) {
      must.add(create(clause));
    }
    final List<Weight> filter = new ArrayList<>();
    for (final Query clause : query.filter()) {
      filter.add(create(clause));
    }
    final List<Weight> should = new ArrayList<>();
    for (final Query clause : query.should()) {
      should.add(create(clause));
    }
    final List<Weight> mustNot = new ArrayList<>();
    for (final Query clause : query.mustNot()) {
      mustNot.add(create(clause));
    }
    if (!query.hasPositiveClause()) {
      must.add(matchAll());
    }
    return new BoolWeight(must, should, filter, mustNot, query.effectiveMinimumShouldMatch());
  }

  private static final class BoolWeight implements Weight {

    private final List<Weight> must;
    private final List<Weight> should;
    private final List<Weight> filter;
    private final List<Weight> mustNot;
    private final int minShould;

    BoolWeight(
        final List<Weight> must,
        final List<Weight> should,
        final List<Weight> filter,
        final List<Weight> mustNot,
        final int minShould) {
      this.must = must;
      this.should = should;
      this.filter = filter;
      this.mustNot = mustNot;
      this.minShould = minShould;
    }

    @Override
    public Scorer scorer(final SegmentReader reader) {
      final Scorer[] mustScorers = requiredScorers(must, reader);
      final Scorer[] filterScorers = requiredScorers(filter, reader);
      if (mustScorers == null || filterScorers == null) {
        return null;
      }
      final Scorer[] shouldScorers = optionalScorers(should, reader);
      final boolean shouldOnly = mustScorers.length == 0 && filterScorers.length == 0;
      final int required = shouldOnly ? Math.max(minShould, 1) : minShould;
      if (shouldOnly && shouldScorers.length == 0) {
        return null;
      }
      if (required > shouldScorers.length) {
        return null;
      }
      return new BoolScorer(
          mustScorers, filterScorers, shouldScorers, optionalScorers(mustNot, reader), required);
    }

    private static Scorer[] requiredScorers(
        final List<Weight> weights, final SegmentReader reader) {
      final Scorer[] scorers = new Scorer[weights.size()];
      for (int i = 0; i < scorers.length; i++) {
        scorers[i] = weights.get(i).scorer(reader);
        if (scorers[i] == null) {
          return null;
        }
      }
      return scorers;
    }

    private static Scorer[] optionalScorers(
        final List<Weight> weights, final SegmentReader reader) {
      final List<Scorer> scorers = new ArrayList<>();
      for (final Weight weight : weights) {
        final Scorer scorer = weight.scorer(reader);
        if (scorer != null) {
          scorers.add(scorer);
        }
      }
      return scorers.toArray(new Scorer[0]);
    }
  }
}
