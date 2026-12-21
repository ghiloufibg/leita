package dev.leita.rest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.IndexSettings;
import dev.leita.core.LeitaMappingException;
import dev.leita.core.Mapping;
import dev.leita.engine.BulkAction;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Turns request bodies into engine inputs and validates their shape. */
final class RequestParsers {

  private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

  private final ObjectMapper json;

  RequestParsers(final ObjectMapper json) {
    this.json = json;
  }

  Map<String, Object> object(final byte[] body) throws IOException {
    if (body == null || body.length == 0) {
      return Map.of();
    }
    return json.readValue(body, OBJECT);
  }

  Map<String, Object> requiredObject(final byte[] body, final String what) throws IOException {
    if (body == null || body.length == 0) {
      throw new BadRequestException("the request needs a JSON body with " + what);
    }
    return json.readValue(body, OBJECT);
  }

  // ---- index creation

  @SuppressWarnings("unchecked")
  Mapping mapping(final Map<String, Object> body) {
    final Object mappings = body.get("mappings");
    if (mappings == null) {
      return Mapping.EMPTY;
    }
    if (!(mappings instanceof Map<?, ?> mappingsMap)) {
      throw new LeitaMappingException("[mappings] must be an object");
    }
    final Object properties = mappingsMap.get("properties");
    if (properties == null) {
      return Mapping.EMPTY;
    }
    if (!(properties instanceof Map<?, ?> propertiesMap)) {
      throw new LeitaMappingException("[properties] must be an object");
    }
    return addProperties(Mapping.EMPTY, "", (Map<String, Object>) propertiesMap);
  }

  @SuppressWarnings("unchecked")
  private static Mapping addProperties(
      final Mapping start, final String prefix, final Map<String, Object> properties) {
    if (properties == null) {
      return start;
    }
    Mapping mapping = start;
    for (final Map.Entry<String, Object> entry : properties.entrySet()) {
      if (!(entry.getValue() instanceof Map<?, ?> raw)) {
        throw new LeitaMappingException(
            "the mapping of [" + entry.getKey() + "] must be an object");
      }
      final Map<String, Object> definition = (Map<String, Object>) raw;
      final String name = prefix + entry.getKey();
      if (definition.get("properties") instanceof Map<?, ?> nested) {
        mapping = addProperties(mapping, name + ".", (Map<String, Object>) nested);
        continue;
      }
      if (!(definition.get("type") instanceof String type)) {
        throw new LeitaMappingException("the mapping of [" + name + "] needs a [type]");
      }
      final FieldType fieldType = FieldType.parse(type);
      final String analyzer =
          fieldType == FieldType.TEXT
              ? String.valueOf(definition.getOrDefault("analyzer", FieldMapping.DEFAULT_ANALYZER))
              : null;
      final int ignoreAbove = definition.get("ignore_above") instanceof Number n ? n.intValue() : 0;
      mapping = mapping.with(new FieldMapping(name, fieldType, analyzer, ignoreAbove));
      if (analyzer != null) {
        dev.leita.analysis.AnalyzerRegistry.get(analyzer);
      }
    }
    return mapping;
  }

  IndexSettings settings(final Map<String, Object> body, final IndexSettings defaults) {
    if (!(body.get("settings") instanceof Map<?, ?> raw)) {
      return defaults;
    }
    IndexSettings settings = defaults;
    for (final Map.Entry<?, ?> entry : raw.entrySet()) {
      final String key = String.valueOf(entry.getKey());
      final Object value = entry.getValue();
      settings =
          switch (key) {
            case "refresh_interval_millis" ->
                settings.withRefreshIntervalMillis(number(key, value));
            case "max_document_bytes" -> settings.withMaxDocumentBytes((int) number(key, value));
            case "merge_factor" -> settings.withMergeFactor((int) number(key, value));
            case "durability" ->
                settings.withDurability(
                    switch (String.valueOf(value).toLowerCase()) {
                      case "request" -> IndexSettings.Durability.REQUEST;
                      case "async" -> IndexSettings.Durability.ASYNC;
                      default ->
                          throw new BadRequestException("durability must be [request] or [async]");
                    });
            default -> throw new BadRequestException("unknown index setting [" + key + "]");
          };
    }
    return settings;
  }

  private static long number(final String key, final Object value) {
    if (value instanceof Number n) {
      return n.longValue();
    }
    throw new BadRequestException("setting [" + key + "] must be a number");
  }

  // ---- bulk

  /** One parsed bulk line pair, with the index it names (null means the one in the URL). */
  record BulkItem(String index, BulkAction action) {}

  List<BulkItem> bulk(final byte[] body) throws IOException {
    final String[] lines = new String(body, StandardCharsets.UTF_8).split("\n");
    final List<BulkItem> items = new ArrayList<>();
    for (int i = 0; i < lines.length; i++) {
      if (lines[i].isBlank()) {
        continue;
      }
      final Map<String, Object> actionLine = json.readValue(lines[i], OBJECT);
      if (actionLine.size() != 1) {
        throw new BadRequestException(
            "line " + (i + 1) + ": an action line must name exactly one action");
      }
      final Map.Entry<String, Object> action = actionLine.entrySet().iterator().next();
      if (!(action.getValue() instanceof Map<?, ?> metadata)) {
        throw new BadRequestException(
            "line " + (i + 1) + ": the action metadata must be an object");
      }
      final String id = metadata.get("_id") == null ? null : String.valueOf(metadata.get("_id"));
      final String index =
          metadata.get("_index") == null ? null : String.valueOf(metadata.get("_index"));
      switch (action.getKey()) {
        case "index" ->
            items.add(new BulkItem(index, BulkAction.index(id, source(lines, ++i, "index"))));
        case "update" -> {
          if (id == null) {
            throw new BadRequestException("line " + (i + 1) + ": update needs an _id");
          }
          final Map<String, Object> wrapper = source(lines, ++i, "update");
          if (!(wrapper.get("doc") instanceof Map<?, ?>)) {
            throw new BadRequestException("line " + (i + 1) + ": update needs a [doc] object");
          }
          items.add(new BulkItem(index, BulkAction.update(id, doc(wrapper))));
        }
        case "delete" -> {
          if (id == null) {
            throw new BadRequestException("line " + (i + 1) + ": delete needs an _id");
          }
          items.add(new BulkItem(index, BulkAction.delete(id)));
        }
        default ->
            throw new BadRequestException(
                "line " + (i + 1) + ": unsupported bulk action [" + action.getKey() + "]");
      }
    }
    return items;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> doc(final Map<String, Object> wrapper) {
    return new LinkedHashMap<>((Map<String, Object>) wrapper.get("doc"));
  }

  private Map<String, Object> source(final String[] lines, final int index, final String action)
      throws IOException {
    if (index >= lines.length || lines[index].isBlank()) {
      throw new BadRequestException(
          "the [" + action + "] action on line " + index + " has no source line");
    }
    return json.readValue(lines[index], OBJECT);
  }
}
