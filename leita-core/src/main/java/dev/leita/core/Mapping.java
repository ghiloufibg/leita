package dev.leita.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record Mapping(Map<String, FieldMapping> fields) {

  public static final Mapping EMPTY = new Mapping(Map.of());

  public Mapping {
    fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
  }

  public FieldMapping get(final String name) {
    return fields.get(name);
  }

  public Mapping with(final FieldMapping field) {
    final FieldMapping existing = fields.get(field.name());
    if (existing != null) {
      if (existing.type() != field.type()) {
        throw new LeitaMappingException(
            "mapping conflict on field ["
                + field.name()
                + "]: existing type ["
                + existing.type().externalName()
                + "], new type ["
                + field.type().externalName()
                + "]");
      }
      return this;
    }
    final Map<String, FieldMapping> copy = new LinkedHashMap<>(fields);
    copy.put(field.name(), field);
    return new Mapping(copy);
  }
}
