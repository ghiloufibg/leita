package dev.leita.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.leita.core.IndexSettings;
import dev.leita.core.Mapping;
import dev.leita.engine.BulkAction;
import dev.leita.engine.BulkResult;
import dev.leita.engine.LeitaEngine;
import dev.leita.engine.LeitaIndex;
import io.javalin.Javalin;
import io.javalin.http.Context;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The HTTP adapter. Request handling is I/O-bound, so it runs on virtual threads; the CPU-bound
 * part, searching segments, happens on the engine's own pool. The API is shaped like
 * Elasticsearch's but is not compatible with it.
 */
public final class RestServer implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(RestServer.class);
  private static final String JSON = "application/json; charset=utf-8";
  private static final String HANDLED = "leita.handled";
  private static final long MAX_BODY_BYTES = 128L * 1024 * 1024;

  private final LeitaEngine engine;
  private final ObjectMapper json = new ObjectMapper();
  private final RequestParsers parsers = new RequestParsers(json);
  private final IndexSettings defaultSettings;
  private Javalin app;

  public RestServer(final LeitaEngine engine) {
    this(engine, IndexSettings.defaults());
  }

  public RestServer(final LeitaEngine engine, final IndexSettings defaultSettings) {
    this.engine = engine;
    this.defaultSettings = defaultSettings;
  }

  public RestServer start(final String host, final int port) {
    app =
        Javalin.create(
            config -> {
              config.concurrency.useVirtualThreads = true;
              config.http.maxRequestSize = MAX_BODY_BYTES;
              config.jetty.host = host;
              config.jetty.port = port;
              routes(config.routes);
              config.routes.exception(Exception.class, this::fail);
              config.routes.error(404, this::unknownRoute);
              config.routes.error(405, this::unknownRoute);
            });
    app.start();
    LOG.info("Leita listening on {}:{}", host, port());
    return this;
  }

  public int port() {
    return app.port();
  }

  @Override
  public void close() {
    if (app != null) {
      app.stop();
    }
  }

  private void routes(final io.javalin.config.RoutesConfig routes) {
    routes.get("/", this::root);
    routes.get("/_cat/indices", this::listIndexes);
    routes.post("/_bulk", ctx -> bulk(ctx, null));

    routes.put("/{index}", this::createIndex);
    routes.delete("/{index}", this::deleteIndex);
    routes.get("/{index}", this::indexInfo);

    routes.post("/{index}/_doc", ctx -> indexDocument(ctx, null));
    routes.put("/{index}/_doc/{id}", ctx -> indexDocument(ctx, ctx.pathParam("id")));
    routes.post("/{index}/_doc/{id}", ctx -> indexDocument(ctx, ctx.pathParam("id")));
    routes.get("/{index}/_doc/{id}", this::getDocument);
    routes.delete("/{index}/_doc/{id}", this::deleteDocument);
    routes.post("/{index}/_update/{id}", this::updateDocument);
    routes.post("/{index}/_bulk", ctx -> bulk(ctx, ctx.pathParam("index")));

    routes.get("/{index}/_search", this::search);
    routes.post("/{index}/_search", this::search);

    routes.post("/{index}/_refresh", ctx -> operation(ctx, LeitaIndex::refresh));
    routes.post("/{index}/_flush", ctx -> operation(ctx, LeitaIndex::flush));
    routes.post(
        "/{index}/_forcemerge",
        ctx -> {
          final int segments = integerParam(ctx, "max_num_segments", 1);
          operation(ctx, index -> index.forceMerge(segments));
        });
    routes.get("/{index}/_stats", ctx -> reply(ctx, 200, ResponseMapper.stats(index(ctx).stats())));
  }

  // ---- responses

  private void reply(final Context ctx, final int status, final Object body) throws IOException {
    ctx.status(status).contentType(JSON).result(json.writeValueAsBytes(body));
  }

  private void fail(final Exception failure, final Context ctx) {
    ctx.attribute(HANDLED, true);
    final ErrorBody error = ErrorBody.from(failure);
    if (error.status() >= 500) {
      LOG.error("request {} {} failed", ctx.method(), ctx.path(), failure);
    }
    try {
      reply(ctx, error.status(), error.body());
    } catch (final IOException e) {
      ctx.status(500).result("{\"status\":500}");
    }
  }

  private void unknownRoute(final Context ctx) throws IOException {
    if (ctx.attribute(HANDLED) != null) {
      return;
    }
    final ErrorBody error =
        ErrorBody.of(
            ctx.status().getCode(),
            "no_handler_exception",
            "no handler found for uri [" + ctx.path() + "] and method [" + ctx.method() + "]");
    reply(ctx, error.status(), error.body());
  }

  private LeitaIndex index(final Context ctx) {
    return engine.index(ctx.pathParam("index"));
  }

  private static int integerParam(final Context ctx, final String name, final int fallback) {
    final String value = ctx.queryParam(name);
    if (value == null) {
      return fallback;
    }
    try {
      return Integer.parseInt(value);
    } catch (final NumberFormatException e) {
      throw new BadRequestException("parameter [" + name + "] must be an integer");
    }
  }

  private static boolean refreshRequested(final Context ctx) {
    final String refresh = ctx.queryParam("refresh");
    return refresh != null && !refresh.equals("false");
  }

  // ---- handlers

  private void root(final Context ctx) throws IOException {
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", "leita");
    body.put("version", "0.1.0");
    body.put("tagline", "leita: to search, to seek");
    reply(ctx, 200, body);
  }

  private void listIndexes(final Context ctx) throws IOException {
    final List<Object> indexes = new ArrayList<>();
    for (final String name : engine.listIndexes()) {
      indexes.add(ResponseMapper.stats(engine.index(name).stats()));
    }
    reply(ctx, 200, indexes);
  }

  private void createIndex(final Context ctx) throws IOException {
    final String name = ctx.pathParam("index");
    final Map<String, Object> body = parsers.object(ctx.bodyAsBytes());
    final Mapping mapping = parsers.mapping(body);
    engine.createIndex(name, mapping, parsers.settings(body, defaultSettings));
    final Map<String, Object> response = new LinkedHashMap<>();
    response.put("acknowledged", true);
    response.put("index", name);
    reply(ctx, 200, response);
  }

  private void deleteIndex(final Context ctx) throws IOException {
    engine.deleteIndex(ctx.pathParam("index"));
    reply(ctx, 200, Map.of("acknowledged", true));
  }

  private void indexInfo(final Context ctx) throws IOException {
    final LeitaIndex index = index(ctx);
    final Map<String, Object> properties = new LinkedHashMap<>();
    index
        .mapping()
        .fields()
        .forEach(
            (name, field) -> {
              final Map<String, Object> definition = new LinkedHashMap<>();
              definition.put("type", field.type().externalName());
              if (field.analyzer() != null) {
                definition.put("analyzer", field.analyzer());
              }
              if (field.ignoreAbove() > 0) {
                definition.put("ignore_above", field.ignoreAbove());
              }
              properties.put(name, definition);
            });
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("index", index.name());
    body.put("mappings", Map.of("properties", properties));
    body.put("stats", ResponseMapper.stats(index.stats()));
    reply(ctx, 200, body);
  }

  private void indexDocument(final Context ctx, final String id) throws IOException {
    final LeitaIndex index = index(ctx);
    final Map<String, Object> source = parsers.requiredObject(ctx.bodyAsBytes(), "the document");
    final BulkResult result = index.index(id, source);
    if (refreshRequested(ctx)) {
      index.refresh();
    }
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("_index", index.name());
    body.put("_id", result.id());
    body.put("result", ResponseMapper.resultName(result));
    reply(ctx, result.outcome() == BulkResult.Outcome.CREATED ? 201 : 200, body);
  }

  private void getDocument(final Context ctx) throws IOException {
    final LeitaIndex index = index(ctx);
    final String id = ctx.pathParam("id");
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("_index", index.name());
    body.put("_id", id);
    body.put("found", true);
    body.put("_source", index.get(id));
    reply(ctx, 200, body);
  }

  private void deleteDocument(final Context ctx) throws IOException {
    final LeitaIndex index = index(ctx);
    final BulkResult result = index.delete(ctx.pathParam("id"));
    if (refreshRequested(ctx)) {
      index.refresh();
    }
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("_index", index.name());
    body.put("_id", result.id());
    body.put("result", ResponseMapper.resultName(result));
    reply(ctx, result.outcome() == BulkResult.Outcome.DELETED ? 200 : 404, body);
  }

  @SuppressWarnings("unchecked")
  private void updateDocument(final Context ctx) throws IOException {
    final LeitaIndex index = index(ctx);
    final Map<String, Object> request = parsers.requiredObject(ctx.bodyAsBytes(), "a [doc] object");
    if (!(request.get("doc") instanceof Map<?, ?> partial)) {
      throw new BadRequestException("the update request needs a [doc] object");
    }
    final BulkResult result = index.update(ctx.pathParam("id"), (Map<String, Object>) partial);
    if (refreshRequested(ctx)) {
      index.refresh();
    }
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("_index", index.name());
    body.put("_id", result.id());
    body.put("result", ResponseMapper.resultName(result));
    reply(ctx, 200, body);
  }

  @SuppressWarnings("unchecked")
  private void search(final Context ctx) throws IOException {
    final LeitaIndex index = index(ctx);
    final Map<String, Object> request = parsers.object(ctx.bodyAsBytes());
    reply(ctx, 200, ResponseMapper.search(index.name(), index.search(request)));
  }

  private void operation(final Context ctx, final java.util.function.Consumer<LeitaIndex> action)
      throws IOException {
    final LeitaIndex index = index(ctx);
    action.accept(index);
    reply(ctx, 200, Map.of("acknowledged", true, "index", index.name()));
  }

  private void bulk(final Context ctx, final String defaultIndex) throws IOException {
    final long started = System.nanoTime();
    final List<RequestParsers.BulkItem> items = parsers.bulk(ctx.bodyAsBytes());
    final List<Object> responses = new ArrayList<>();
    boolean errors = false;
    final java.util.Set<LeitaIndex> touched = new java.util.LinkedHashSet<>();
    int from = 0;
    while (from < items.size()) {
      final String target = indexOf(items.get(from), defaultIndex);
      int to = from;
      while (to < items.size() && indexOf(items.get(to), defaultIndex).equals(target)) {
        to++;
      }
      final List<BulkAction> actions = new ArrayList<>();
      for (final RequestParsers.BulkItem item : items.subList(from, to)) {
        actions.add(item.action());
      }
      final List<Object> runResponses = new ArrayList<>();
      final LeitaIndex index;
      List<BulkResult> results;
      try {
        index = engine.index(target);
        touched.add(index);
        results = index.bulk(actions);
      } catch (final RuntimeException e) {
        results = null;
        for (int i = from; i < to; i++) {
          errors = true;
          runResponses.add(itemResponse(items.get(i).action(), target, null, e));
        }
      }
      if (results != null) {
        for (int i = 0; i < results.size(); i++) {
          errors |= results.get(i).failed();
          runResponses.add(itemResponse(actions.get(i), target, results.get(i), null));
        }
      }
      responses.addAll(runResponses);
      from = to;
    }
    if (refreshRequested(ctx)) {
      touched.forEach(LeitaIndex::refresh);
    }
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("took", (System.nanoTime() - started) / 1_000_000);
    body.put("errors", errors);
    body.put("items", responses);
    reply(ctx, 200, body);
  }

  private static String indexOf(final RequestParsers.BulkItem item, final String defaultIndex) {
    final String target = item.index() != null ? item.index() : defaultIndex;
    if (target == null) {
      throw new BadRequestException("a bulk action needs an index, in the URL or in its metadata");
    }
    return target;
  }

  private static Map<String, Object> itemResponse(
      final BulkAction action,
      final String index,
      final BulkResult result,
      final RuntimeException failure) {
    final RuntimeException error = failure != null ? failure : result.error();
    final Map<String, Object> item = new LinkedHashMap<>();
    item.put("_index", index);
    item.put("_id", result != null ? result.id() : action.id());
    if (error != null) {
      final ErrorBody body = ErrorBody.from(error);
      item.put("status", body.status());
      item.put("error", body.body().get("error"));
    } else {
      item.put("result", ResponseMapper.resultName(result));
      item.put("status", result.outcome() == BulkResult.Outcome.CREATED ? 201 : 200);
    }
    return Map.of(action.type().name().toLowerCase(), item);
  }
}
