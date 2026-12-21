package dev.leita.search.exec;

import dev.leita.core.FieldType;
import dev.leita.core.FieldValues;
import dev.leita.search.query.RangeQuery;

/** Turns the bounds of a range query into an inclusive range over the encoded doc values. */
final class NumericBounds {

  private NumericBounds() {}

  /** Returns {min, max} inclusive, or null when no value can satisfy the bounds. */
  static long[] resolve(
      final FieldType type, final RangeQuery.Bound lower, final RangeQuery.Bound upper) {
    long min = Long.MIN_VALUE;
    long max = Long.MAX_VALUE;
    if (lower != null) {
      final Long value = lowerBound(type, lower);
      if (value == null) {
        return null;
      }
      min = value;
    }
    if (upper != null) {
      final Long value = upperBound(type, upper);
      if (value == null) {
        return null;
      }
      max = value;
    }
    return min > max ? null : new long[] {min, max};
  }

  private static Long lowerBound(final FieldType type, final RangeQuery.Bound bound) {
    if (type != FieldType.DOUBLE && isFractional(bound.value())) {
      return (long) Math.ceil(((Number) bound.value()).doubleValue());
    }
    final long encoded = FieldValues.encodeNumeric(type, bound.value());
    if (bound.inclusive()) {
      return encoded;
    }
    return encoded == Long.MAX_VALUE ? null : encoded + 1;
  }

  private static Long upperBound(final FieldType type, final RangeQuery.Bound bound) {
    if (type != FieldType.DOUBLE && isFractional(bound.value())) {
      return (long) Math.floor(((Number) bound.value()).doubleValue());
    }
    final long encoded = FieldValues.encodeNumeric(type, bound.value());
    if (bound.inclusive()) {
      return encoded;
    }
    return encoded == Long.MIN_VALUE ? null : encoded - 1;
  }

  private static boolean isFractional(final Object value) {
    if (value instanceof Double || value instanceof Float) {
      final double d = ((Number) value).doubleValue();
      return d != Math.rint(d) && !Double.isInfinite(d);
    }
    return false;
  }
}
