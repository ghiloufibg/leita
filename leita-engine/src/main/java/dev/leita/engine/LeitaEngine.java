package dev.leita.engine;

import dev.leita.core.IndexSettings;
import dev.leita.core.LeitaIndexException;
import dev.leita.core.LeitaNotFoundException;
import dev.leita.core.Mapping;
import dev.leita.index.IndexWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The only entry point the adapters use: manages the indexes of a data directory. Searching a
 * segment is CPU-bound, so segments are searched on a fixed pool of platform threads sized to the
 * CPU count; request handling, which waits on I/O, is left to the caller's (virtual) threads.
 */
public final class LeitaEngine implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(LeitaEngine.class);
  private static final String SETTINGS_FILE = "settings.properties";

  private final Path dataDirectory;
  private final IndexSettings defaults;
  private final ExecutorService searchPool;
  private final Map<String, LeitaIndex> indexes = new ConcurrentHashMap<>();

  private LeitaEngine(final Path dataDirectory, final IndexSettings defaults) {
    this.dataDirectory = dataDirectory;
    this.defaults = defaults;
    this.searchPool =
        Executors.newFixedThreadPool(
            defaults.searchThreads(),
            runnable -> {
              final Thread thread = new Thread(runnable, "leita-search");
              thread.setDaemon(true);
              return thread;
            });
  }

  public static LeitaEngine open(final Path dataDirectory) {
    return open(dataDirectory, IndexSettings.defaults());
  }

  /** Opens every index found in the directory, replaying their translogs after a crash. */
  public static LeitaEngine open(final Path dataDirectory, final IndexSettings defaults) {
    try {
      Files.createDirectories(dataDirectory);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot create " + dataDirectory, e);
    }
    final LeitaEngine engine = new LeitaEngine(dataDirectory, defaults);
    try (Stream<Path> children = Files.list(dataDirectory)) {
      for (final Path child : (Iterable<Path>) children::iterator) {
        if (Files.exists(child.resolve(SETTINGS_FILE))) {
          final String name = child.getFileName().toString();
          engine.indexes.put(
              name,
              new LeitaIndex(
                  name,
                  IndexWriter.open(child, readSettings(child, defaults), Mapping.EMPTY),
                  engine.searchPool));
          LOG.info("opened index [{}]", name);
        }
      }
    } catch (final IOException e) {
      engine.close();
      throw new UncheckedIOException("cannot list " + dataDirectory, e);
    } catch (final RuntimeException e) {
      engine.close();
      throw e;
    }
    return engine;
  }

  public synchronized LeitaIndex createIndex(final String name, final Mapping mapping) {
    return createIndex(name, mapping, defaults);
  }

  public synchronized LeitaIndex createIndex(
      final String name, final Mapping mapping, final IndexSettings settings) {
    IndexNames.validate(name);
    if (indexes.containsKey(name)) {
      throw new LeitaIndexException("index [" + name + "] already exists");
    }
    final Path directory = dataDirectory.resolve(name);
    writeSettings(directory, settings);
    final LeitaIndex index =
        new LeitaIndex(name, IndexWriter.open(directory, settings, mapping), searchPool);
    indexes.put(name, index);
    return index;
  }

  public synchronized void deleteIndex(final String name) {
    final LeitaIndex index = index(name);
    indexes.remove(name);
    index.close();
    deleteRecursively(dataDirectory.resolve(name));
  }

  public LeitaIndex index(final String name) {
    final LeitaIndex index = indexes.get(name);
    if (index == null) {
      throw new LeitaNotFoundException("index [" + name + "] not found");
    }
    return index;
  }

  public boolean exists(final String name) {
    return indexes.containsKey(name);
  }

  public List<String> listIndexes() {
    final List<String> names = new ArrayList<>(indexes.keySet());
    names.sort(Comparator.naturalOrder());
    return names;
  }

  @Override
  public synchronized void close() {
    for (final LeitaIndex index : indexes.values()) {
      try {
        index.close();
      } catch (final RuntimeException e) {
        LOG.error("failed to close index [{}]", index.name(), e);
      }
    }
    indexes.clear();
    searchPool.shutdownNow();
  }

  // ---- per-index settings

  private static void writeSettings(final Path directory, final IndexSettings settings) {
    try {
      Files.createDirectories(directory);
      final Properties properties = new Properties();
      properties.setProperty(
          "refresh_interval_millis", Long.toString(settings.refreshIntervalMillis()));
      properties.setProperty("durability", settings.durability().name());
      properties.setProperty("max_document_bytes", Integer.toString(settings.maxDocumentBytes()));
      properties.setProperty("merge_factor", Integer.toString(settings.mergeFactor()));
      try (OutputStream out = Files.newOutputStream(directory.resolve(SETTINGS_FILE))) {
        properties.store(out, "Leita index settings");
      }
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot write settings in " + directory, e);
    }
  }

  private static IndexSettings readSettings(final Path directory, final IndexSettings defaults) {
    final Properties properties = new Properties();
    try (InputStream in = Files.newInputStream(directory.resolve(SETTINGS_FILE))) {
      properties.load(in);
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot read settings in " + directory, e);
    }
    return defaults
        .withRefreshIntervalMillis(
            Long.parseLong(
                properties.getProperty(
                    "refresh_interval_millis", Long.toString(defaults.refreshIntervalMillis()))))
        .withDurability(
            IndexSettings.Durability.valueOf(
                properties.getProperty("durability", defaults.durability().name())))
        .withMaxDocumentBytes(
            Integer.parseInt(
                properties.getProperty(
                    "max_document_bytes", Integer.toString(defaults.maxDocumentBytes()))))
        .withMergeFactor(
            Integer.parseInt(
                properties.getProperty("merge_factor", Integer.toString(defaults.mergeFactor()))));
  }

  private static void deleteRecursively(final Path directory) {
    try (Stream<Path> files = Files.walk(directory)) {
      for (final Path file : files.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(file);
      }
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot delete " + directory, e);
    }
  }
}
