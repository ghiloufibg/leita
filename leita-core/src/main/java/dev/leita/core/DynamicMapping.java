package dev.leita.core;

import java.math.BigInteger;
import java.util.List;

public final class DynamicMapping {

  private DynamicMapping() {}

  /** Mappings created when a field is seen for the first time; strings get a keyword subfield. */
  public static List<FieldMapping> create(final String name, final Object firstValue) {
    return switch (firstValue) {
      case Boolean ignored -> List.of(FieldMapping.of(name, FieldType.BOOLEAN));
      case Integer ignored -> List.of(FieldMapping.of(name, FieldType.LONG));
      case Long ignored -> List.of(FieldMapping.of(name, FieldType.LONG));
      case Short ignored -> List.of(FieldMapping.of(name, FieldType.LONG));
      case Byte ignored -> List.of(FieldMapping.of(name, FieldType.LONG));
      case BigInteger ignored -> List.of(FieldMapping.of(name, FieldType.LONG));
      case Number ignored -> List.of(FieldMapping.of(name, FieldType.DOUBLE));
      case String s when FieldValues.looksLikeDate(s) ->
          List.of(FieldMapping.of(name, FieldType.DATE));
      case String ignored ->
          List.of(
              FieldMapping.of(name, FieldType.TEXT),
              new FieldMapping(
                  name + FieldMapping.KEYWORD_SUFFIX,
                  FieldType.KEYWORD,
                  null,
                  FieldMapping.DYNAMIC_IGNORE_ABOVE));
      default ->
          throw new LeitaMappingException(
              "cannot infer a mapping for field [" + name + "] from value [" + firstValue + "]");
    };
  }
}
