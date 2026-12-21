package dev.leita.core;

public record FieldMapping(String name, FieldType type, String analyzer, int ignoreAbove) {

  public static final String DEFAULT_ANALYZER = "standard";
  public static final String KEYWORD_SUFFIX = ".keyword";
  public static final int DYNAMIC_IGNORE_ABOVE = 256;

  public FieldMapping {
    if (name == null || name.isBlank()) {
      throw new LeitaMappingException("field name must not be blank");
    }
  }

  public static FieldMapping of(final String name, final FieldType type) {
    return new FieldMapping(name, type, type == FieldType.TEXT ? DEFAULT_ANALYZER : null, 0);
  }

  public static FieldMapping text(final String name, final String analyzer) {
    return new FieldMapping(name, FieldType.TEXT, analyzer, 0);
  }
}
