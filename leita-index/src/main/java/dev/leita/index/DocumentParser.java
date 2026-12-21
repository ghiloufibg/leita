package dev.leita.index;

import dev.leita.analysis.Analyzer;
import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.core.DynamicMapping;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.FieldValues;
import dev.leita.core.LeitaMappingException;
import dev.leita.core.Mapping;
import dev.leita.core.SourceFlattener;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DocumentParser {

  /** Extra distance between the values of a multi-valued text field, so phrases never span them. */
  public static final int POSITION_GAP = 100;

  public record Result(ParsedDocument document, Mapping mapping) {}

  private DocumentParser() {}

  public static Result parse(
      final String id, final Map<String, Object> source, final Mapping current) {
    Mapping mapping = current;
    final Map<String, ParsedDocument.Field> parsed = new LinkedHashMap<>();
    for (final Map.Entry<String, List<Object>> entry : SourceFlattener.flatten(source).entrySet()) {
      final String name = entry.getKey();
      final List<Object> values = entry.getValue();
      FieldMapping field = mapping.get(name);
      if (field == null) {
        for (final FieldMapping created : DynamicMapping.create(name, values.get(0))) {
          mapping = mapping.with(created);
        }
        field = mapping.get(name);
      }
      putIfPresent(parsed, parseField(field, values));
      if (field.type() == FieldType.TEXT) {
        final FieldMapping keyword = mapping.get(name + FieldMapping.KEYWORD_SUFFIX);
        if (keyword != null && keyword.type() == FieldType.KEYWORD) {
          putIfPresent(parsed, parseField(keyword, values));
        }
      }
    }
    return new Result(new ParsedDocument(id, source, parsed), mapping);
  }

  private static void putIfPresent(
      final Map<String, ParsedDocument.Field> parsed, final ParsedDocument.Field field) {
    if (!field.isEmpty()) {
      parsed.put(field.mapping().name(), field);
    }
  }

  static ParsedDocument.Field parseField(final FieldMapping field, final List<Object> values) {
    try {
      return switch (field.type()) {
        case TEXT -> parseText(field, values);
        case KEYWORD -> parseKeyword(field, values);
        default -> parseNumeric(field, values);
      };
    } catch (final IllegalArgumentException e) {
      throw new LeitaMappingException(
          "failed to parse field ["
              + field.name()
              + "] of type ["
              + field.type().externalName()
              + "]: "
              + e.getMessage(),
          e);
    }
  }

  private static ParsedDocument.Field parseText(
      final FieldMapping field, final List<Object> values) {
    final Analyzer analyzer = AnalyzerRegistry.get(field.analyzer());
    final List<Token> tokens = new ArrayList<>();
    int base = 0;
    for (final Object value : values) {
      final List<Token> analyzed = analyzer.analyze(FieldValues.toKeyword(value));
      int last = -1;
      for (final Token token : analyzed) {
        tokens.add(
            new Token(
                token.term(), base + token.position(), token.startOffset(), token.endOffset()));
        last = token.position();
      }
      if (last >= 0) {
        base += last + 1 + POSITION_GAP;
      }
    }
    return new ParsedDocument.Field(field, tokens, null, null);
  }

  private static ParsedDocument.Field parseKeyword(
      final FieldMapping field, final List<Object> values) {
    final Set<String> distinct = new LinkedHashSet<>();
    for (final Object value : values) {
      final String term = FieldValues.toKeyword(value);
      if (field.ignoreAbove() == 0 || term.length() <= field.ignoreAbove()) {
        distinct.add(term);
      }
    }
    return new ParsedDocument.Field(field, null, List.copyOf(distinct), null);
  }

  private static ParsedDocument.Field parseNumeric(
      final FieldMapping field, final List<Object> values) {
    final long[] numbers = new long[values.size()];
    for (int i = 0; i < numbers.length; i++) {
      numbers[i] = FieldValues.encodeNumeric(field.type(), values.get(i));
    }
    Arrays.sort(numbers);
    return new ParsedDocument.Field(field, null, null, numbers);
  }
}
