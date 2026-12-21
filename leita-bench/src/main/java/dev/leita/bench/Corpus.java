package dev.leita.bench;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.Mapping;
import java.util.List;

public interface Corpus {

  String name();

  List<BenchDoc> documents();

  /** The mapping every benchmark index uses: analyzed title and body, keyword category. */
  static Mapping mapping() {
    return Mapping.EMPTY
        .with(FieldMapping.text("title", "english"))
        .with(FieldMapping.text("body", "english"))
        .with(FieldMapping.of("category", FieldType.KEYWORD));
  }
}
