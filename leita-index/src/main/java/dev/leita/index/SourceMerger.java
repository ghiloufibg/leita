package dev.leita.index;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Merges a partial document into an existing one: objects merge recursively, anything else
 * replaces.
 */
public final class SourceMerger {

  private SourceMerger() {}

  @SuppressWarnings("unchecked")
  public static Map<String, Object> merge(
      final Map<String, Object> base, final Map<String, Object> partial) {
    final Map<String, Object> merged = new LinkedHashMap<>(base);
    for (final Map.Entry<String, Object> entry : partial.entrySet()) {
      final Object existing = merged.get(entry.getKey());
      if (existing instanceof Map<?, ?> existingMap
          && entry.getValue() instanceof Map<?, ?> update) {
        merged.put(
            entry.getKey(), merge((Map<String, Object>) existingMap, (Map<String, Object>) update));
      } else {
        merged.put(entry.getKey(), entry.getValue());
      }
    }
    return merged;
  }
}
