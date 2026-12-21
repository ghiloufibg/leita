package dev.leita.core;

import java.util.Locale;

public enum FieldType {
  TEXT,
  KEYWORD,
  LONG,
  DOUBLE,
  DATE,
  BOOLEAN;

  public static FieldType parse(final String name) {
    try {
      return valueOf(name.toUpperCase(Locale.ROOT));
    } catch (final IllegalArgumentException e) {
      throw new LeitaMappingException("unknown field type [" + name + "]");
    }
  }

  public String externalName() {
    return name().toLowerCase(Locale.ROOT);
  }

  public boolean hasPostings() {
    return this == TEXT || this == KEYWORD;
  }

  public boolean hasPositions() {
    return this == TEXT;
  }

  public boolean hasNorms() {
    return this == TEXT;
  }

  public boolean isNumeric() {
    return !hasPostings();
  }
}
