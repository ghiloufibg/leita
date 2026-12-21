package dev.leita.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;

/** Coercion between JSON-like values and the typed values stored by each field type. */
public final class FieldValues {

  private FieldValues() {}

  public static String toKeyword(final Object value) {
    return switch (value) {
      case String s -> s;
      case Boolean b -> b.toString();
      case Number n -> numberToString(n);
      default -> throw new IllegalArgumentException("cannot use [" + value + "] as a string");
    };
  }

  private static String numberToString(final Number n) {
    if (n instanceof Double || n instanceof Float) {
      final double d = n.doubleValue();
      if (d == Math.rint(d) && Math.abs(d) < 1e15) {
        return Long.toString((long) d);
      }
    }
    return n.toString();
  }

  public static long toLong(final Object value) {
    return switch (value) {
      case Long l -> l;
      case Integer i -> i;
      case Short s -> s;
      case Byte b -> b;
      case BigInteger bi -> bi.longValueExact();
      case Double d -> exactLong(d);
      case Float f -> exactLong(f);
      case BigDecimal bd -> bd.longValueExact();
      case String s -> parseLong(s);
      default -> throw new IllegalArgumentException("cannot use [" + value + "] as a long");
    };
  }

  private static long exactLong(final double d) {
    if (d != Math.rint(d) || Double.isInfinite(d)) {
      throw new IllegalArgumentException("[" + d + "] is not a whole number");
    }
    return (long) d;
  }

  private static long parseLong(final String s) {
    try {
      return Long.parseLong(s.trim());
    } catch (final NumberFormatException e) {
      throw new IllegalArgumentException("cannot parse [" + s + "] as a long");
    }
  }

  public static double toDouble(final Object value) {
    return switch (value) {
      case Number n -> n.doubleValue();
      case String s -> parseDouble(s);
      default -> throw new IllegalArgumentException("cannot use [" + value + "] as a double");
    };
  }

  private static double parseDouble(final String s) {
    try {
      final double d = Double.parseDouble(s.trim());
      if (Double.isNaN(d) || Double.isInfinite(d)) {
        throw new IllegalArgumentException("[" + s + "] is not a finite number");
      }
      return d;
    } catch (final NumberFormatException e) {
      throw new IllegalArgumentException("cannot parse [" + s + "] as a double");
    }
  }

  public static boolean toBoolean(final Object value) {
    return switch (value) {
      case Boolean b -> b;
      case String s when s.equals("true") -> true;
      case String s when s.equals("false") -> false;
      default -> throw new IllegalArgumentException("cannot use [" + value + "] as a boolean");
    };
  }

  public static long toDateMillis(final Object value) {
    return switch (value) {
      case Long l -> l;
      case Integer i -> i;
      case String s -> parseDate(s.trim());
      default -> throw new IllegalArgumentException("cannot use [" + value + "] as a date");
    };
  }

  private static long parseDate(final String s) {
    try {
      return Long.parseLong(s);
    } catch (final NumberFormatException ignored) {
      // not epoch millis, try the ISO formats
    }
    try {
      return Instant.parse(s).toEpochMilli();
    } catch (final DateTimeParseException ignored) {
      // next format
    }
    try {
      return OffsetDateTime.parse(s).toInstant().toEpochMilli();
    } catch (final DateTimeParseException ignored) {
      // next format
    }
    try {
      return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli();
    } catch (final DateTimeParseException ignored) {
      // next format
    }
    try {
      return LocalDate.parse(s).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
    } catch (final DateTimeParseException e) {
      throw new IllegalArgumentException("cannot parse [" + s + "] as a date");
    }
  }

  public static boolean looksLikeDate(final String s) {
    if (s.length() < 10 || !Character.isDigit(s.charAt(0)) || s.charAt(4) != '-') {
      return false;
    }
    try {
      parseDate(s);
      return true;
    } catch (final IllegalArgumentException e) {
      return false;
    }
  }

  /** Doc values keep every numeric type as a long whose natural order is the value order. */
  public static long encodeNumeric(final FieldType type, final Object value) {
    return switch (type) {
      case LONG -> toLong(value);
      case DATE -> toDateMillis(value);
      case BOOLEAN -> toBoolean(value) ? 1L : 0L;
      case DOUBLE -> doubleToSortable(toDouble(value));
      default -> throw new IllegalArgumentException(type + " has no numeric doc values");
    };
  }

  public static Object decodeNumeric(final FieldType type, final long encoded) {
    return switch (type) {
      case LONG, DATE -> encoded;
      case BOOLEAN -> encoded != 0L;
      case DOUBLE -> sortableToDouble(encoded);
      default -> throw new IllegalArgumentException(type + " has no numeric doc values");
    };
  }

  public static long doubleToSortable(final double value) {
    final long bits = Double.doubleToLongBits(value);
    return bits ^ ((bits >> 63) & Long.MAX_VALUE);
  }

  public static double sortableToDouble(final long sortable) {
    return Double.longBitsToDouble(sortable ^ ((sortable >> 63) & Long.MAX_VALUE));
  }
}
