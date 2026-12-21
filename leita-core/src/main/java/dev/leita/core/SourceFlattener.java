package dev.leita.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SourceFlattener {

  private SourceFlattener() {}

  /** Nested objects become dotted field names, arrays become multiple values, nulls are dropped. */
  public static Map<String, List<Object>> flatten(final Map<String, Object> source) {
    final Map<String, List<Object>> out = new LinkedHashMap<>();
    flattenInto("", source, out);
    return out;
  }

  private static void flattenInto(
      final String prefix, final Map<?, ?> map, final Map<String, List<Object>> out) {
    for (final Map.Entry<?, ?> entry : map.entrySet()) {
      addValue(prefix + entry.getKey(), entry.getValue(), out);
    }
  }

  private static void addValue(
      final String name, final Object value, final Map<String, List<Object>> out) {
    switch (value) {
      case null -> {}
      case Map<?, ?> nested -> flattenInto(name + ".", nested, out);
      case Collection<?> values -> {
        for (final Object element : values) {
          addValue(name, element, out);
        }
      }
      default -> out.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }
  }
}
