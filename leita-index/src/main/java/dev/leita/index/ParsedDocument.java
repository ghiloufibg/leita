package dev.leita.index;

import dev.leita.analysis.Token;
import dev.leita.core.FieldMapping;
import java.util.List;
import java.util.Map;

public record ParsedDocument(String id, Map<String, Object> source, Map<String, Field> fields) {

  /** Values of one document for one field; only the member matching the field type is set. */
  public record Field(
      FieldMapping mapping, List<Token> tokens, List<String> terms, long[] numbers) {

    public int length() {
      return tokens == null ? 0 : tokens.size();
    }

    public boolean isEmpty() {
      if (tokens != null) {
        return tokens.isEmpty();
      }
      if (terms != null) {
        return terms.isEmpty();
      }
      return numbers == null || numbers.length == 0;
    }
  }
}
