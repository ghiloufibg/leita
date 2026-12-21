package dev.leita.search.highlight;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.FieldValues;
import dev.leita.core.Mapping;
import dev.leita.core.SourceFlattener;
import dev.leita.search.HighlightSpec;
import dev.leita.search.query.BoolQuery;
import dev.leita.search.query.ConstantScoreQuery;
import dev.leita.search.query.FuzzyQuery;
import dev.leita.search.query.MatchQuery;
import dev.leita.search.query.PhraseQuery;
import dev.leita.search.query.PrefixQuery;
import dev.leita.search.query.Query;
import dev.leita.search.query.TermQuery;
import dev.leita.search.query.TermsQuery;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Wraps the terms that made a text field match in the configured tags. */
public final class Highlighter {

  private static final int MAX_FRAGMENTS = 5;

  private Highlighter() {}

  private record Needles(Set<String> terms, List<String> prefixes) {

    boolean matches(final String term) {
      if (terms.contains(term)) {
        return true;
      }
      for (final String prefix : prefixes) {
        if (term.startsWith(prefix)) {
          return true;
        }
      }
      return false;
    }
  }

  public static Map<String, List<String>> highlight(
      final Query query,
      final Mapping mapping,
      final Map<String, Object> source,
      final HighlightSpec spec) {
    final Map<String, Needles> needles = new HashMap<>();
    collect(query, mapping, needles);
    final Map<String, List<Object>> values = SourceFlattener.flatten(source);
    final Map<String, List<String>> result = new LinkedHashMap<>();
    for (final String field : spec.fields()) {
      final FieldMapping fieldMapping = mapping.get(field);
      final Needles fieldNeedles = needles.get(field);
      if (fieldMapping == null || fieldNeedles == null || !values.containsKey(field)) {
        continue;
      }
      final List<String> fragments = new ArrayList<>();
      for (final Object value : values.get(field)) {
        final String fragment =
            fragment(fieldMapping, FieldValues.toKeyword(value), fieldNeedles, spec);
        if (fragment != null && fragments.size() < MAX_FRAGMENTS) {
          fragments.add(fragment);
        }
      }
      if (!fragments.isEmpty()) {
        result.put(field, fragments);
      }
    }
    return result;
  }

  private static String fragment(
      final FieldMapping mapping,
      final String text,
      final Needles needles,
      final HighlightSpec spec) {
    final List<Token> matches = new ArrayList<>();
    if (mapping.type() == FieldType.TEXT) {
      for (final Token token : AnalyzerRegistry.get(mapping.analyzer()).analyze(text)) {
        if (needles.matches(token.term())) {
          matches.add(token);
        }
      }
    } else if (mapping.type() == FieldType.KEYWORD && needles.matches(text)) {
      matches.add(new Token(text, 0, 0, text.length()));
    }
    if (matches.isEmpty()) {
      return null;
    }
    int windowStart = 0;
    int windowEnd = text.length();
    if (text.length() > spec.fragmentSize() * 2) {
      windowStart = Math.max(0, matches.get(0).startOffset() - spec.fragmentSize() / 3);
      windowEnd = Math.min(text.length(), windowStart + spec.fragmentSize());
      windowStart = moveBackToWhitespace(text, windowStart);
      windowEnd = Math.max(windowEnd, matches.get(0).endOffset());
      windowEnd = moveForwardToWhitespace(text, windowEnd);
    }
    final StringBuilder out = new StringBuilder();
    int cursor = windowStart;
    for (final Token token : matches) {
      if (token.startOffset() < cursor || token.endOffset() > windowEnd) {
        continue;
      }
      out.append(text, cursor, token.startOffset())
          .append(spec.preTag())
          .append(text, token.startOffset(), token.endOffset())
          .append(spec.postTag());
      cursor = token.endOffset();
    }
    out.append(text, cursor, windowEnd);
    return out.toString();
  }

  private static int moveBackToWhitespace(final String text, final int from) {
    int i = from;
    while (i > 0 && !Character.isWhitespace(text.charAt(i - 1))) {
      i--;
    }
    return i;
  }

  private static int moveForwardToWhitespace(final String text, final int from) {
    int i = from;
    while (i < text.length() && !Character.isWhitespace(text.charAt(i))) {
      i++;
    }
    return i;
  }

  private static void collect(
      final Query query, final Mapping mapping, final Map<String, Needles> needles) {
    switch (query) {
      case TermQuery q -> add(needles, q.field()).terms().add(safeKeyword(q.value()));
      case TermsQuery q -> {
        for (final Object value : q.values()) {
          add(needles, q.field()).terms().add(safeKeyword(value));
        }
      }
      case MatchQuery q -> addAnalyzed(needles, mapping, q.field(), q.text());
      case PhraseQuery q -> addAnalyzed(needles, mapping, q.field(), q.text());
      case PrefixQuery q -> add(needles, q.field()).prefixes().add(q.prefix());
      case FuzzyQuery q -> add(needles, q.field()).terms().add(q.value());
      case BoolQuery q -> {
        q.must().forEach(clause -> collect(clause, mapping, needles));
        q.should().forEach(clause -> collect(clause, mapping, needles));
        q.filter().forEach(clause -> collect(clause, mapping, needles));
      }
      case ConstantScoreQuery q -> collect(q.filter(), mapping, needles);
      default -> {}
    }
  }

  private static String safeKeyword(final Object value) {
    try {
      return FieldValues.toKeyword(value);
    } catch (final IllegalArgumentException e) {
      return String.valueOf(value);
    }
  }

  private static Needles add(final Map<String, Needles> needles, final String field) {
    return needles.computeIfAbsent(field, k -> new Needles(new HashSet<>(), new ArrayList<>()));
  }

  private static void addAnalyzed(
      final Map<String, Needles> needles,
      final Mapping mapping,
      final String field,
      final String text) {
    final FieldMapping fieldMapping = mapping.get(field);
    if (fieldMapping == null) {
      return;
    }
    if (fieldMapping.type() == FieldType.TEXT) {
      for (final Token token : AnalyzerRegistry.get(fieldMapping.analyzer()).analyze(text)) {
        add(needles, field).terms().add(token.term());
      }
    } else {
      add(needles, field).terms().add(text);
    }
  }
}
