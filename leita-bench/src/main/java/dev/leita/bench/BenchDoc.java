package dev.leita.bench;

import java.util.LinkedHashMap;
import java.util.Map;

public record BenchDoc(String id, String title, String body, String category) {

  public Map<String, Object> source() {
    final Map<String, Object> source = new LinkedHashMap<>();
    source.put("title", title);
    source.put("body", body);
    source.put("category", category);
    return source;
  }
}
